package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.MemberTransactionType;
import com.catering.common.OrderItemStatus;
import com.catering.common.OrderStatus;
import com.catering.common.PaymentMethod;
import com.catering.common.PaymentStatus;
import com.catering.dto.LastSettledOrderVO;
import com.catering.dto.PosReceiptVO;
import com.catering.dto.ReceiptLogVO;
import com.catering.entity.BizOrder;
import com.catering.entity.DiningTable;
import com.catering.entity.Member;
import com.catering.entity.MemberTransaction;
import com.catering.entity.OperationLog;
import com.catering.entity.OrderItem;
import com.catering.entity.PaymentRecord;
import com.catering.entity.Store;
import com.catering.entity.SysUser;
import com.catering.mapper.BizOrderMapper;
import com.catering.mapper.DiningTableMapper;
import com.catering.mapper.MemberMapper;
import com.catering.mapper.MemberTransactionMapper;
import com.catering.mapper.OperationLogMapper;
import com.catering.mapper.OrderItemMapper;
import com.catering.mapper.PaymentRecordMapper;
import com.catering.mapper.StoreMapper;
import com.catering.mapper.SysUserMapper;
import com.catering.security.LoginUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;

/**
 * POS 小票数据与打印记录（I-13，任务书 3.3 P-07、4.6 表13、10.2）。
 *
 * <h3>边界</h3>
 * 只允许打印<b>已结账</b>订单（status=3），否则 4004；重打只写 operation_log，
 * <b>不生成支付记录、不改订单/桌台状态</b>。小票数据全部由服务端组装，金额直接取订单落库值。
 *
 * <h3>时间与序号</h3>
 * 下单/结账/打印时间都在服务端格式化为 {@code yyyy-MM-dd HH:mm:ss}，前端不使用本地时钟；
 * {@code printCount} 是已完成的打印日志条数（不含本次），前端页脚显示「第 printCount+1 次」，
 * 重打后用日志接口返回的计数刷新。<b>并发下两个终端可能得到同一序号，不作为对账依据。</b>
 *
 * <h3>不可观测项（如实登记）</h3>
 * 浏览器无法判断用户取消、缺纸/离线等硬件失败；日志只记录前端上报的可观测三态
 * （PRINTED = beforeprint 已触发、BLOCKED = 限时内未触发、ERROR = JS 异常），不是出纸凭证。
 *
 * <h3>会员储值小票（I-25）</h3>
 * 仅支付方式为 5 时按 {@code member_transaction(type=2, order_id=本单)} 取最新一条消费流水：
 * {@code memberBalanceAfter} 取该笔流水的 {@code balance_after}（历史快照，不随后续消费变化），
 * 再按流水 {@code member_id} 查同店未删除会员取手机号掩码；查不到时对应字段置 null 并 warn，
 * <b>绝不因小票只读查询失败而影响 200 返回</b>。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PosReceiptService {

    public static final String ACTION_PRINT = "打印小票";
    public static final String ACTION_REPRINT = "重打小票";

    public static final String RESULT_PRINTED = "PRINTED";
    public static final String RESULT_BLOCKED = "BLOCKED";
    public static final String RESULT_ERROR = "ERROR";

    /** 可观测三态白名单；包内共享，I-14 交班报表打印上报复用同一套定义。 */
    static final Set<String> RESULTS = Set.of(RESULT_PRINTED, RESULT_BLOCKED, RESULT_ERROR);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final BizOrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;
    private final PaymentRecordMapper paymentMapper;
    private final StoreMapper storeMapper;
    private final DiningTableMapper tableMapper;
    private final SysUserMapper sysUserMapper;
    private final OperationLogMapper operationLogMapper;
    private final OperationLogService operationLog;
    private final MemberTransactionMapper memberTransactionMapper;
    private final MemberMapper memberMapper;

    /** 小票数据：服务端组装，只读、无副作用（预览不计入打印次数）。 */
    public PosReceiptVO receipt(LoginUser user, Long orderId) {
        Long storeId = requireStore(user);
        BizOrder order = requireSettledOrder(storeId, orderId);
        Store store = storeMapper.selectById(storeId);
        List<OrderItem> items = activeItems(orderId);
        PaymentRecord paid = paidRecord(storeId, orderId);
        boolean memberBalance = paid != null
                && Integer.valueOf(PaymentMethod.MEMBER_BALANCE.getCode()).equals(paid.getMethod());
        MemberReceiptInfo memberInfo = memberBalance
                ? memberReceiptInfo(storeId, orderId, order.getOrderNo())
                : MemberReceiptInfo.NONE;
        return new PosReceiptVO(
                storeNameOf(store),
                order.getTableNo(),
                order.getOrderNo(),
                format(order.getCreatedAt()),
                format(order.getSettledAt()),
                items.stream().map(this::toItem).toList(),
                money(order.getTotalAmount()),
                money(order.getDiscountAmount()),
                money(order.getPayAmount()),
                paid == null ? null : paid.getMethod(),
                paid == null ? "未知" : PaymentMethod.labelOf(paid.getMethod()),
                isMockPay(paid),
                cashierOf(user, paid),
                format(LocalDateTime.now()),
                printCount(storeId, orderId),
                memberInfo.phoneMasked(),
                memberInfo.balanceAfter()
        );
    }

    /**
     * 记录一次打印尝试：第 1 次 action=打印小票，之后为重打小票；detail 含订单号、序号、结果与内容摘要。
     * 返回包含本次的累计次数与服务端打印时间，供前端刷新页脚。
     */
    public ReceiptLogVO log(LoginUser user, Long orderId, String resultRaw) {
        Long storeId = requireStore(user);
        String result = normalizeResult(resultRaw);
        BizOrder order = requireSettledOrder(storeId, orderId);
        int seq = printCount(storeId, orderId) + 1;
        String action = seq == 1 ? ACTION_PRINT : ACTION_REPRINT;
        int lines = activeItems(orderId).size();
        String detail = "订单 " + order.getOrderNo()
                + " 第" + seq + "次打印 结果=" + result
                + " 明细" + lines + "行"
                + " 合计=" + money(order.getTotalAmount())
                + " 优惠=" + money(order.getDiscountAmount())
                + " 应收=" + money(order.getPayAmount());
        operationLog.record(user, action, OperationLogService.OBJECT_ORDER, orderId, detail);
        log.info("POS 小票打印记录 storeId={} orderNo={} seq={} result={}", storeId, order.getOrderNo(), seq, result);
        return new ReceiptLogVO(seq, action, format(LocalDateTime.now()));
    }

    /** 补打入口：该桌最近一张已结账订单（只返回定位字段）。 */
    public LastSettledOrderVO lastSettled(LoginUser user, Long tableId) {
        Long storeId = requireStore(user);
        DiningTable table = tableMapper.selectById(tableId);
        if (table == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "桌台不存在");
        }
        if (!storeId.equals(table.getStoreId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权操作其他门店的桌台");
        }
        BizOrder order = orderMapper.selectOne(new LambdaQueryWrapper<BizOrder>()
                .eq(BizOrder::getStoreId, storeId)
                .eq(BizOrder::getTableId, tableId)
                .eq(BizOrder::getStatus, OrderStatus.SETTLED.getCode())
                .orderByDesc(BizOrder::getSettledAt)
                .orderByDesc(BizOrder::getId)
                .last("LIMIT 1"));
        if (order == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "该桌没有已结账订单");
        }
        return new LastSettledOrderVO(order.getId(), order.getOrderNo(), format(order.getSettledAt()));
    }

    // ------------------------------------------------------------------ 内部

    private BizOrder requireSettledOrder(Long storeId, Long orderId) {
        BizOrder order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        if (!storeId.equals(order.getStoreId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权操作其他门店的订单");
        }
        if (!Integer.valueOf(OrderStatus.SETTLED.getCode()).equals(order.getStatus())) {
            throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                    "订单当前为「" + OrderStatus.labelOf(order.getStatus()) + "」，不允许打印小票");
        }
        return order;
    }

    private List<OrderItem> activeItems(Long orderId) {
        return orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, orderId)
                .ne(OrderItem::getStatus, OrderItemStatus.REFUNDED.getCode())
                .orderByAsc(OrderItem::getId));
    }

    private PaymentRecord paidRecord(Long storeId, Long orderId) {
        return paymentMapper.selectOne(new LambdaQueryWrapper<PaymentRecord>()
                .eq(PaymentRecord::getStoreId, storeId)
                .eq(PaymentRecord::getOrderId, orderId)
                .eq(PaymentRecord::getStatus, PaymentStatus.PAID.getCode())
                .orderByDesc(PaymentRecord::getId)
                .last("LIMIT 1"));
    }

    /**
     * 会员储值小票补充信息（I-25）：仅方法 5 调用。
     * 消费流水缺失 → 两字段 null；会员缺失或手机号为空 → 仅卡号 null、余额仍取流水；全程只读不阻断。
     * （{@code @TableLogic} 自动追加 {@code deleted=0}。）
     */
    private MemberReceiptInfo memberReceiptInfo(Long storeId, Long orderId, String orderNo) {
        MemberTransaction tx = memberTransactionMapper.selectOne(new LambdaQueryWrapper<MemberTransaction>()
                .eq(MemberTransaction::getStoreId, storeId)
                .eq(MemberTransaction::getOrderId, orderId)
                .eq(MemberTransaction::getType, MemberTransactionType.PAY.getCode())
                .orderByDesc(MemberTransaction::getId)
                .last("LIMIT 1"));
        if (tx == null) {
            log.warn("小票会员信息降级：储值订单缺少消费流水 storeId={} orderId={} orderNo={}",
                    storeId, orderId, orderNo);
            return MemberReceiptInfo.NONE;
        }
        BigDecimal balanceAfter = money(tx.getBalanceAfter());
        Member member = memberMapper.selectOne(new LambdaQueryWrapper<Member>()
                .eq(Member::getStoreId, storeId)
                .eq(Member::getId, tx.getMemberId()));
        if (member == null || blank(member.getPhone())) {
            log.warn("小票会员信息降级：消费流水对应会员缺失或手机号为空 storeId={} orderId={} orderNo={} memberId={}",
                    storeId, orderId, orderNo, tx.getMemberId());
            return new MemberReceiptInfo(null, balanceAfter);
        }
        return new MemberReceiptInfo(maskPhone(member.getPhone()), balanceAfter);
    }

    /** 手机号掩码：11 位 → 前 3 + **** + 后 4；其他非空 → ****；空 → null。 */
    static String maskPhone(String phone) {
        if (blank(phone)) {
            return null;
        }
        String value = phone.trim();
        if (value.length() == 11) {
            return value.substring(0, 3) + "****" + value.substring(7);
        }
        return "****";
    }

    private record MemberReceiptInfo(String phoneMasked, BigDecimal balanceAfter) {
        static final MemberReceiptInfo NONE = new MemberReceiptInfo(null, null);
    }

    private int printCount(Long storeId, Long orderId) {
        Long count = operationLogMapper.selectCount(new LambdaQueryWrapper<OperationLog>()
                .eq(OperationLog::getStoreId, storeId)
                .eq(OperationLog::getObjectType, OperationLogService.OBJECT_ORDER)
                .eq(OperationLog::getObjectId, orderId)
                .in(OperationLog::getAction, ACTION_PRINT, ACTION_REPRINT));
        return count == null ? 0 : count.intValue();
    }

    /**
     * 收银员回退链：支付记录操作人（含软删账号）real_name → username → 当前令牌 real_name/username → 「未知」。
     * 账号被软删/停用后仍能从 {@link SysUserMapper#selectRawById} 取到姓名，避免小票退化成「未知」。
     */
    private String cashierOf(LoginUser user, PaymentRecord paid) {
        String name = null;
        if (paid != null && paid.getOperatorId() != null && paid.getOperatorId() > 0) {
            SysUser operator = sysUserMapper.selectRawById(paid.getOperatorId());
            if (operator != null) {
                name = firstNonBlank(operator.getRealName(), operator.getUsername());
            }
        }
        if (blank(name) && user != null) {
            name = firstNonBlank(user.getRealName(), user.getUsername());
        }
        return blank(name) ? "未知" : name;
    }

    private static boolean isMockPay(PaymentRecord paid) {
        if (paid == null) {
            return false;
        }
        Integer method = paid.getMethod();
        return Integer.valueOf(PaymentMethod.WECHAT.getCode()).equals(method)
                || Integer.valueOf(PaymentMethod.ALIPAY.getCode()).equals(method);
    }

    private static String storeNameOf(Store store) {
        return store == null || blank(store.getStoreName()) ? "未知门店" : store.getStoreName();
    }

    private static String normalizeResult(String raw) {
        String value = raw == null ? "" : raw.trim().toUpperCase();
        if (!RESULTS.contains(value)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "打印结果只能是 PRINTED / BLOCKED / ERROR");
        }
        return value;
    }

    private PosReceiptVO.Item toItem(OrderItem item) {
        return new PosReceiptVO.Item(item.getId(), item.getDishName(), item.getSkuName(),
                item.getQuantity(), money(item.getPrice()), money(item.getAmount()));
    }

    private static BigDecimal money(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value).setScale(2, RoundingMode.HALF_UP);
    }

    private static String format(LocalDateTime value) {
        return value == null ? "" : TIME.format(value);
    }

    private static Long requireStore(LoginUser user) {
        if (user == null || user.getStoreId() == null || user.getStoreId() <= 0) {
            throw new BizException(ErrorCode.FORBIDDEN, "总部账号不能操作门店 POS，请使用门店账号");
        }
        return user.getStoreId();
    }

    private static boolean blank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String firstNonBlank(String first, String second) {
        return blank(first) ? second : first;
    }
}