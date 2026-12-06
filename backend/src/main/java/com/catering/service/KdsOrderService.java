package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.OrderStatus;
import com.catering.dto.IncrementalPullVO;
import com.catering.dto.KdsOrderVO;
import com.catering.entity.BizOrder;
import com.catering.entity.OrderItem;
import com.catering.mapper.BizOrderMapper;
import com.catering.mapper.OrderItemMapper;
import com.catering.security.LoginUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 后厨看板服务（I-09，任务书 K-01~K-06）。
 *
 * <h3>状态流转只允许 0→1、1→2</h3>
 * 全部靠条件更新 {@code WHERE id=? AND store_id=? AND status=<from>}：
 * 影响行数 0 就是状态不允许（跳级、逆向、并发重复点击），一律 4004，并在 message 里带上<b>当前</b>状态标签。
 * 不做「先查再判断再更新」的乐观路径——那中间有窗口，并发两次接单会都成功。
 *
 * <h3>为什么明细状态不回滚整单</h3>
 * 整单的条件更新才是权威：明细可能因历史数据或人工改库与整单不同步，
 * 若因为明细 0 行就把整单回滚，会把一次本来成功的接单变成失败。明细只做「能推就推」。
 *
 * <h3>推送</h3>
 * 事务提交后（afterCommit）才推 {@code ORDER_STATUS}；{@link PushService} 内部已把所有异常吞成 warn，
 * 推送失败不影响状态流转结果，也不补发（补偿属 I-10）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KdsOrderService {

    /** 单次拉取上限：超过只记 warn 并返回最新 200 张，不静默截断业务语义。 */
    static final int ACTIVE_LIMIT = 200;

    /** 增量单次上限，与 {@link #ACTIVE_LIMIT} 同级；超限返回 hasMore 由前端回退整表。 */
    static final int INCREMENTAL_LIMIT = 200;

    /**
     * 游标回退窗口（秒）。事务可能先写 updated_at 再延迟提交：若增量恰好在「写入之后、提交之前」跑，
     * 该行 updated_at 已早于推进后的游标，之后再查就永远捞不到。回退窗口把这段边界重新覆盖，
     * 重复行由订单号 upsert 幂等吸收（宁可重复不可漏）。
     */
    static final long CURSOR_LOOKBACK_SECONDS = 10;

    /** since 超前服务器时间超过这个量，判定单位用错（把秒当毫秒），直接 4001。 */
    private static final long SINCE_FUTURE_TOLERANCE_MS = 5 * 60 * 1000L;

    static final String ACTION_ACCEPT = "接单";
    static final String ACTION_READY = "出餐";

    private final BizOrderMapper orderMapper;
    private final OrderItemMapper itemMapper;
    private final OperationLogService operationLogService;
    private final PushService pushService;

    /**
     * 看板列表：门店 + 三种活动状态。
     * <ul>
     *   <li>待接单 / 制作中：<b>不限创建时间</b>——昨晚 22:59 下单、今早仍在制作的单不能因跨天消失；</li>
     *   <li>已出餐：只保留「今日创建或今日出餐」，给历史区留数据，又不让历史单无限堆积；</li>
     *   <li>排序 {@code created_at DESC}（新单自然在顶），最多 200 张。</li>
     * </ul>
     */
    public List<KdsOrderVO> activeList(LoginUser user) {
        Long storeId = requireStore(user);
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();

        long matched = orderMapper.selectCount(activeFilter(storeId, todayStart));
        List<BizOrder> orders = orderMapper.selectList(activeFilter(storeId, todayStart)
                .orderByDesc(BizOrder::getCreatedAt)
                .orderByDesc(BizOrder::getId)
                .last("LIMIT " + ACTIVE_LIMIT));
        if (matched > ACTIVE_LIMIT) {
            log.warn("后厨列表命中 {} 张活动订单，超过上限 {}，本次只返回最新 {} 张 storeId={}",
                    matched, ACTIVE_LIMIT, ACTIVE_LIMIT, storeId);
        }
        return toVOs(orders);
    }

    /**
     * 增量拉取：本店 {@code updated_at >= (since - 回退窗口)} 的全部状态订单（I-10）。
     *
     * <h3>为什么要回退窗口</h3>
     * 事务先写 {@code updated_at}、后提交；增量若落在两者之间并推进了游标，这一行的 updated_at
     * 就落到新游标之前，之后永远查不到（永久缺卡）。回退 {@link #CURSOR_LOOKBACK_SECONDS} 秒把这
     * 段边界重新覆盖，重复行由前端按订单号 upsert 吸收。
     *
     * <h3>边界与游标</h3>
     * 用 {@code >=}（含边界）：同一秒产生的多条订单不会漏；{@code serverTime} 在查询前取，保证
     * 「查询期间发生的更新」下次仍会被 {@code >=} 捞到。返回全部状态 0–5（终态由前端移除）。
     *
     * <h3>索引事实</h3>
     * {@code biz_order} 只有 {@code idx_order_store_created / idx_order_store_status / idx_order_table}，
     * <b>没有 updated_at 索引</b>：本查询走 store_id 前缀 + 回表过滤（本店订单扫描 + 过滤）。
     * 单店量级与 {@link #INCREMENTAL_LIMIT} 上限下可接受；加索引需改 {@code sql/schema.sql}，未做。
     */
    public IncrementalPullVO incremental(LoginUser user, String sinceRaw) {
        Long storeId = requireStore(user);
        long since = parseSince(sinceRaw);

        // 游标取查询前的服务端时间并取整到秒（列是秒精度 DATETIME），只由服务端给。
        long serverTime = (System.currentTimeMillis() / 1000L) * 1000L;
        long effectiveSince = Math.max(0L, since - CURSOR_LOOKBACK_SECONDS * 1000L);
        LocalDateTime sinceTime = LocalDateTime.ofInstant(
                Instant.ofEpochMilli(effectiveSince), ZoneId.systemDefault());

        // 多取一行判断是否超限，避免再发一次 count。
        List<BizOrder> rows = orderMapper.selectList(new LambdaQueryWrapper<BizOrder>()
                .eq(BizOrder::getStoreId, storeId)
                .ge(BizOrder::getUpdatedAt, sinceTime)
                .orderByAsc(BizOrder::getUpdatedAt)
                .orderByAsc(BizOrder::getId)
                .last("LIMIT " + (INCREMENTAL_LIMIT + 1)));

        boolean hasMore = rows.size() > INCREMENTAL_LIMIT;
        if (hasMore) {
            rows = rows.subList(0, INCREMENTAL_LIMIT);
            log.warn("后厨增量命中超过上限 {}，返回 hasMore=true 由前端回退整表 storeId={} since={}",
                    INCREMENTAL_LIMIT, storeId, since);
        }
        return new IncrementalPullVO(serverTime, hasMore, toVOs(rows));
    }

    /** since 必须是毫秒时间戳：缺省 / 非数字 / 非正数 / 超前太多（秒当毫秒）一律 4001。 */
    private long parseSince(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(ErrorCode.PARAM_ERROR, "since 不能为空，必须是毫秒时间戳");
        }
        long value;
        try {
            value = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.PARAM_ERROR, "since 必须是毫秒时间戳");
        }
        if (value <= 0L) {
            throw new BizException(ErrorCode.PARAM_ERROR, "since 必须是毫秒时间戳");
        }
        if (value > System.currentTimeMillis() + SINCE_FUTURE_TOLERANCE_MS) {
            throw new BizException(ErrorCode.PARAM_ERROR, "since 超前服务器时间，疑似把秒当毫秒");
        }
        return value;
    }

    /** 接单：0→1，写 accepted_at。 */
    @Transactional
    public KdsOrderVO accept(LoginUser user, Long orderId) {
        return transition(user, orderId, OrderStatus.PENDING.getCode(), OrderStatus.COOKING.getCode(),
                ACTION_ACCEPT);
    }

    /** 出餐：1→2，写 ready_at。 */
    @Transactional
    public KdsOrderVO ready(LoginUser user, Long orderId) {
        return transition(user, orderId, OrderStatus.COOKING.getCode(), OrderStatus.READY.getCode(),
                ACTION_READY);
    }

    private KdsOrderVO transition(LoginUser user, Long orderId, int from, int to, String action) {
        Long storeId = requireStore(user);
        BizOrder order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        if (!storeId.equals(order.getStoreId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权操作其他门店的订单");
        }

        LambdaUpdateWrapper<BizOrder> update = new LambdaUpdateWrapper<BizOrder>()
                .eq(BizOrder::getId, orderId)
                .eq(BizOrder::getStoreId, storeId)
                .eq(BizOrder::getStatus, from)
                .set(BizOrder::getStatus, to);
        if (to == OrderStatus.COOKING.getCode()) {
            update.setSql("accepted_at = NOW()");
        } else {
            update.setSql("ready_at = NOW()");
        }
        if (orderMapper.update(null, update) == 0) {
            BizOrder current = orderMapper.selectById(orderId);
            String label = current == null ? "不存在" : OrderStatus.labelOf(current.getStatus());
            throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                    "订单当前为「" + label + "」，不允许" + action);
        }

        // 明细随整单推进；0 行不回滚整单，理由见类注释。
        itemMapper.update(null, new LambdaUpdateWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, orderId)
                .eq(OrderItem::getStatus, from)
                .set(OrderItem::getStatus, to));

        operationLogService.record(user, action, OperationLogService.OBJECT_ORDER, orderId,
                "订单 " + order.getOrderNo() + " " + action + "（" + from + "→" + to + "）");
        pushAfterCommit(storeId, order.getOrderNo(), from, to);
        return toVOs(List.of(orderMapper.selectById(orderId))).get(0);
    }

    /**
     * 门店只从令牌取；总部（storeId=0）本轮拒绝进入 KDS，与 I-08 推送通道口径一致。
     * 403 而不是 4001：这是「角色允许但端不支持」，不是参数错误。
     */
    private Long requireStore(LoginUser user) {
        Long storeId = user == null ? null : user.getStoreId();
        if (storeId == null || storeId == 0L) {
            throw new BizException(ErrorCode.FORBIDDEN, "总部账号暂不支持后厨看板，请用门店账号登录");
        }
        return storeId;
    }

    /** 活动订单过滤条件。每次新建实例：selectCount 与 selectList 各自追加排序/limit，不能复用同一个 wrapper。 */
    private LambdaQueryWrapper<BizOrder> activeFilter(Long storeId, LocalDateTime todayStart) {
        return new LambdaQueryWrapper<BizOrder>()
                .eq(BizOrder::getStoreId, storeId)
                .and(w -> w.in(BizOrder::getStatus, OrderStatus.PENDING.getCode(), OrderStatus.COOKING.getCode())
                        .or(x -> x.eq(BizOrder::getStatus, OrderStatus.READY.getCode())
                                .and(y -> y.ge(BizOrder::getCreatedAt, todayStart)
                                        .or(z -> z.ge(BizOrder::getReadyAt, todayStart)))));
    }

    /** 批量查明细，避免 N+1；同一订单内按明细 id 升序。 */
    private List<KdsOrderVO> toVOs(List<BizOrder> orders) {
        if (orders.isEmpty()) {
            return List.of();
        }
        List<Long> orderIds = orders.stream().map(BizOrder::getId).toList();
        Map<Long, List<OrderItem>> itemsByOrder = itemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                        .in(OrderItem::getOrderId, orderIds)
                        .orderByAsc(OrderItem::getId))
                .stream()
                .collect(Collectors.groupingBy(OrderItem::getOrderId));
        return orders.stream()
                .map(order -> KdsOrderVO.of(order, itemsByOrder.getOrDefault(order.getId(), List.of())))
                .toList();
    }

    /** 提交后才推。无事务时立即推（测试或后续被非事务调用时也不会漏）。 */
    private void pushAfterCommit(Long storeId, String orderNo, int from, int to) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            pushService.pushOrderStatus(storeId, orderNo, from, to);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                pushService.pushOrderStatus(storeId, orderNo, from, to);
            }
        });
    }
}