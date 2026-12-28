package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.catering.common.BizException;
import com.catering.common.DiningTableStatus;
import com.catering.common.ErrorCode;
import com.catering.common.OrderItemStatus;
import com.catering.common.OrderStatus;
import com.catering.common.PaymentMethod;
import com.catering.common.PaymentStatus;
import com.catering.common.RefundAuditStatus;
import com.catering.common.RefundType;
import com.catering.dto.RefundApplyRequest;
import com.catering.dto.RefundAuditRequest;
import com.catering.dto.RefundItemVO;
import com.catering.dto.RefundVO;
import com.catering.entity.BizOrder;
import com.catering.entity.DiningTable;
import com.catering.entity.OrderItem;
import com.catering.entity.PaymentRecord;
import com.catering.entity.RefundItem;
import com.catering.entity.RefundRecord;
import com.catering.mapper.BizOrderMapper;
import com.catering.mapper.DiningTableMapper;
import com.catering.mapper.OrderItemMapper;
import com.catering.mapper.PaymentRecordMapper;
import com.catering.mapper.RefundItemMapper;
import com.catering.mapper.RefundRecordMapper;
import com.catering.security.LoginUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

/**
 * POS 退款与整单取消（I-14，任务书 P-08、4.1、4.5、7.5）。
 *
 * <h3>状态边界</h3>
 * 退款只允许订单 {@code status=3}；整单退款与「最后一条单品退完」把订单 3→5，
 * 单品部分退款订单保持 3。取消只允许 0→4。全部条件更新，影响 0 行即 4004 句式。
 *
 * <h3>待审核</h3>
 * 收银员超阈值（单笔 &gt; 50 元、比例 &gt; 30%、跨日）时落 {@code audit_status=0}：
 * <b>订单状态、库存、推送都不变</b>；店长审核通过才执行退款与库存回补，驳回写
 * {@code audit_remark} 并记日志。同一订单同时只允许一条待审核退款单（整单/单品共用）。
 *
 * <h3>金额</h3>
 * 单品退款按折前金额占比分摊整单优惠：{@code HALF_UP(item.amount × pay_amount / total_amount, 2)}；
 * 覆盖全部有效明细时最后一行用 {@code pay_amount − 已通过退款合计} 兜底，
 * 保证 {@code Σ refund_item.amount = refund_record.amount} 且累计不超过已支付金额。
 *
 * <h3>库存与锁</h3>
 * 审核执行时逐条「明细 status != 3 → 3」条件更新，<b>rows=1 才回补</b>（releaseStock 无幂等）。
 * 退款/审核只锁订单行（不改桌台，不请求桌台锁）；取消锁「桌台 → 订单」，与结算同序。
 *
 * <h3>会员储值退款回补（I-24）</h3>
 * 直接执行与审核通过共用 {@link #executeRefund}：在库存回补之后，若该单已支付记录 {@code method=5}（会员储值），
 * 按 PAY 流水定位会员→余额同额回补、{@code total_pay} 同额回退→写 REFUND 流水与日志；
 * 查不到 PAY 流水按数据异常 5000 抛错回滚。非储值单路径不变（refund_record / payment_record 口径不变）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PosRefundService {

    static final String ACTION_APPLY = "退款申请";
    static final String ACTION_APPROVE = "退款审核通过";
    static final String ACTION_REJECT = "退款审核驳回";
    static final String ACTION_CANCEL = "取消订单";

    private final BizOrderMapper orderMapper;
    private final OrderItemMapper itemMapper;
    private final DiningTableMapper tableMapper;
    private final RefundRecordMapper refundMapper;
    private final RefundItemMapper refundItemMapper;
    private final PaymentRecordMapper paymentMapper;
    private final OrderService orderService;
    private final OperationLogService operationLog;
    private final PushService pushService;
    private final PosMemberService posMemberService;

    // ------------------------------------------------------------------ 申请

    /**
     * 退款申请：整单或单品。收银员超阈值 → 待审核（不动订单/库存/推送）；
     * 阈值内或店长发起 → 直接执行并回补库存。
     */
    @Transactional
    public RefundVO apply(LoginUser user, RefundApplyRequest request) {
        Long storeId = requireStore(user);
        RefundType type = RefundType.of(request.refundType());
        if (type == null) {
            throw param("退款类型只能是 1 整单退款 / 2 单品退款");
        }
        String reason = trim(request.reason());
        if (reason.isEmpty()) {
            throw param("退款原因不能为空");
        }
        if (reason.length() > 255) {
            throw param("退款原因不能超过 255 个字符");
        }
        boolean hasItems = request.itemIds() != null && !request.itemIds().isEmpty();
        if (type == RefundType.WHOLE && hasItems) {
            throw param("整单退款不接受明细参数");
        }
        if (type == RefundType.ITEM && !hasItems) {
            throw param("单品退款必须选择明细");
        }

        BizOrder snapshot = orderMapper.selectById(request.orderId());
        if (snapshot == null) {
            throw notFound("订单不存在");
        }
        if (!storeId.equals(snapshot.getStoreId())) {
            throw forbidden("无权操作其他门店的订单");
        }

        BizOrder order = lockOrder(storeId, request.orderId());
        if (!Integer.valueOf(OrderStatus.SETTLED.getCode()).equals(order.getStatus())) {
            throw orderNotAllowed(order, "退款");
        }
        long pending = refundMapper.selectCount(new LambdaQueryWrapper<RefundRecord>()
                .eq(RefundRecord::getStoreId, storeId)
                .eq(RefundRecord::getOrderId, order.getId())
                .eq(RefundRecord::getAuditStatus, RefundAuditStatus.PENDING.getCode()));
        if (pending > 0) {
            throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                    "该订单已有待审核的退款申请，不允许重复申请");
        }
        if (type == RefundType.WHOLE) {
            long approvedWhole = refundMapper.selectCount(new LambdaQueryWrapper<RefundRecord>()
                    .eq(RefundRecord::getStoreId, storeId)
                    .eq(RefundRecord::getOrderId, order.getId())
                    .eq(RefundRecord::getRefundType, RefundType.WHOLE.getCode())
                    .eq(RefundRecord::getAuditStatus, RefundAuditStatus.APPROVED.getCode()));
            if (approvedWhole > 0) {
                throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                        "该订单已完成整单退款，不允许重复退款");
            }
        }

        List<OrderItem> active = activeItems(order.getId());
        if (active.isEmpty()) {
            throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                    "订单当前为「已退款」，不允许退款");
        }
        List<OrderItem> targets = type == RefundType.WHOLE
                ? active : selectItems(storeId, order.getId(), request.itemIds(), active);

        BigDecimal total = money(order.getTotalAmount());
        BigDecimal pay = money(order.getPayAmount());
        if (total.signum() <= 0 || pay.signum() <= 0) {
            throw param("订单金额异常，不能退款");
        }
        BigDecimal refunded = approvedRefunded(storeId, order.getId());
        BigDecimal remaining = pay.subtract(refunded).setScale(2, RoundingMode.HALF_UP);
        if (remaining.signum() <= 0) {
            throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED, "该订单已无可退金额");
        }
        Map<Long, BigDecimal> alloc = allocate(targets, total, pay, remaining, targets.size() == active.size());
        BigDecimal amount = alloc.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
        if (amount.signum() <= 0) {
            throw param("退款金额必须大于 0");
        }
        if (amount.compareTo(remaining) > 0) {
            throw param("退款金额超过可退余额");
        }

        boolean direct = RefundPolicy.directAllowed(user, amount, pay, order.getSettledAt());
        PaymentRecord paid = paidRecord(storeId, order.getId());
        LocalDateTime now = LocalDateTime.now();

        RefundRecord record = new RefundRecord();
        record.setRefundNo(nextRefundNo());
        record.setStoreId(storeId);
        record.setOrderId(order.getId());
        record.setOrderNo(order.getOrderNo());
        record.setPaymentId(paid == null ? 0L : paid.getId());
        record.setRefundType(type.getCode());
        record.setAmount(amount);
        record.setReason(reason);
        record.setAuditStatus(direct ? RefundAuditStatus.APPROVED.getCode()
                : RefundAuditStatus.PENDING.getCode());
        record.setApplyUserId(userId(user));
        if (direct) {
            record.setAuditUserId(userId(user));
            record.setAuditAt(now);
            record.setAuditRemark("");
        }
        record.setCreatedAt(now);
        record.setUpdatedAt(now);
        insertRefund(record);
        insertRefundItems(record, alloc);

        if (direct) {
            executeRefund(user, order, alloc, record.getRefundNo());
        }
        operationLog.record(user, ACTION_APPLY, OperationLogService.OBJECT_ORDER, order.getId(),
                "订单 " + order.getOrderNo() + " 退款单 " + record.getRefundNo()
                        + " 类型=" + type.getLabel() + " 金额=" + amount
                        + " 审核=" + (direct ? "阈值内直接通过" : "待审核")
                        + " 原因=" + reason
                        + (direct ? " 申请人=" + displayName(user) + " 审核人=" + displayName(user) : ""));
        log.info("退款申请 storeId={} orderNo={} refundNo={} type={} amount={} direct={}",
                storeId, order.getOrderNo(), record.getRefundNo(), type.getCode(), amount, direct);
        return toVOs(List.of(record)).get(0);
    }

    // ------------------------------------------------------------------ 审核

    /** 审核通过：先条件更新退款单 0→1，再按 refund_item 逐条执行；订单已 5 时 4004。 */
    @Transactional
    public RefundVO approve(LoginUser user, Long refundId) {
        Long storeId = requireStore(user);
        RefundRecord snapshot = requireRefund(storeId, refundId);
        if (!Integer.valueOf(RefundAuditStatus.PENDING.getCode()).equals(snapshot.getAuditStatus())) {
            // 重复审核（已通过/已驳回）先按退款单状态拒绝，句式是「退款单当前为…」
            throw refundNotAllowed(refundId, storeId);
        }
        BizOrder order = lockOrder(storeId, snapshot.getOrderId());
        if (!Integer.valueOf(OrderStatus.SETTLED.getCode()).equals(order.getStatus())) {
            throw orderNotAllowed(order, "审核退款");
        }
        LocalDateTime now = LocalDateTime.now();
        int rows = refundMapper.update(null, new LambdaUpdateWrapper<RefundRecord>()
                .eq(RefundRecord::getId, refundId)
                .eq(RefundRecord::getStoreId, storeId)
                .eq(RefundRecord::getAuditStatus, RefundAuditStatus.PENDING.getCode())
                .set(RefundRecord::getAuditStatus, RefundAuditStatus.APPROVED.getCode())
                .set(RefundRecord::getAuditUserId, userId(user))
                .set(RefundRecord::getAuditAt, now)
                .set(RefundRecord::getAuditRemark, ""));
        if (rows == 0) {
            throw refundNotAllowed(refundId, storeId);
        }
        Map<Long, BigDecimal> alloc = refundItems(refundId).stream()
                .collect(Collectors.toMap(RefundItem::getOrderItemId, RefundItem::getAmount,
                        (a, b) -> a, LinkedHashMap::new));
        if (alloc.isEmpty()) {
            throw new BizException(ErrorCode.ERROR, "退款单缺少明细，无法审核");
        }
        executeRefund(user, order, alloc, snapshot.getRefundNo());
        operationLog.record(user, ACTION_APPROVE, OperationLogService.OBJECT_ORDER, order.getId(),
                "退款单 " + snapshot.getRefundNo() + " 订单 " + order.getOrderNo()
                        + " 金额=" + money(snapshot.getAmount())
                        + " 申请人=" + snapshot.getApplyUserId()
                        + " 审核人=" + displayName(user));
        log.info("退款审核通过 storeId={} refundNo={} orderNo={} amount={}",
                storeId, snapshot.getRefundNo(), order.getOrderNo(), snapshot.getAmount());
        return toVOs(List.of(requireRefund(storeId, refundId))).get(0);
    }

    /** 审核驳回：退款单 0→2，写驳回原因；订单、库存、支付记录均不变。 */
    @Transactional
    public RefundVO reject(LoginUser user, Long refundId, RefundAuditRequest request) {
        Long storeId = requireStore(user);
        RefundRecord snapshot = requireRefund(storeId, refundId);
        String reason = trim(request == null ? null : request.reason());
        if (reason.isEmpty()) {
            throw param("驳回原因不能为空");
        }
        if (reason.length() > 255) {
            throw param("驳回原因不能超过 255 个字符");
        }
        LocalDateTime now = LocalDateTime.now();
        int rows = refundMapper.update(null, new LambdaUpdateWrapper<RefundRecord>()
                .eq(RefundRecord::getId, refundId)
                .eq(RefundRecord::getStoreId, storeId)
                .eq(RefundRecord::getAuditStatus, RefundAuditStatus.PENDING.getCode())
                .set(RefundRecord::getAuditStatus, RefundAuditStatus.REJECTED.getCode())
                .set(RefundRecord::getAuditUserId, userId(user))
                .set(RefundRecord::getAuditAt, now)
                .set(RefundRecord::getAuditRemark, reason));
        if (rows == 0) {
            throw refundNotAllowed(refundId, storeId);
        }
        operationLog.record(user, ACTION_REJECT, OperationLogService.OBJECT_ORDER, snapshot.getOrderId(),
                "退款单 " + snapshot.getRefundNo() + " 订单 " + snapshot.getOrderNo()
                        + " 驳回原因=" + reason
                        + " 申请人=" + snapshot.getApplyUserId()
                        + " 审核人=" + displayName(user));
        log.info("退款审核驳回 storeId={} refundNo={} amount={}", storeId, snapshot.getRefundNo(), snapshot.getAmount());
        return toVOs(List.of(requireRefund(storeId, refundId))).get(0);
    }

    // ------------------------------------------------------------------ 查询

    /** 待审核列表（店长）：本店、按申请时间升序。 */
    public List<RefundVO> pending(LoginUser user) {
        Long storeId = requireStore(user);
        List<RefundRecord> records = refundMapper.selectList(new LambdaQueryWrapper<RefundRecord>()
                .eq(RefundRecord::getStoreId, storeId)
                .eq(RefundRecord::getAuditStatus, RefundAuditStatus.PENDING.getCode())
                .orderByAsc(RefundRecord::getCreatedAt)
                .orderByAsc(RefundRecord::getId));
        return toVOs(records);
    }

    /** 某订单的全部退款记录（申请人与店长都可看，用于对账展示）。 */
    public List<RefundVO> byOrder(LoginUser user, Long orderId) {
        Long storeId = requireStore(user);
        BizOrder order = orderMapper.selectById(orderId);
        if (order == null) {
            throw notFound("订单不存在");
        }
        if (!storeId.equals(order.getStoreId())) {
            throw forbidden("无权查看其他门店的订单");
        }
        return toVOs(refundMapper.selectList(new LambdaQueryWrapper<RefundRecord>()
                .eq(RefundRecord::getStoreId, storeId)
                .eq(RefundRecord::getOrderId, orderId)
                .orderByAsc(RefundRecord::getId)));
    }

    // ------------------------------------------------------------------ 取消

    /**
     * 整单取消：只允许 0→4。锁桌台 → 订单；明细逐条置 3 并回补；
     * 该桌已无未结账订单且桌台为 2 时回退 2→1（任何情况都不置 0）。
     */
    @Transactional
    public void cancel(LoginUser user, Long orderId, String reason) {
        Long storeId = requireStore(user);
        String cancelReason = trim(reason).isEmpty() ? "收银员取消" : trim(reason);
        if (cancelReason.length() > 255) {
            cancelReason = cancelReason.substring(0, 255);
        }
        BizOrder snapshot = orderMapper.selectById(orderId);
        if (snapshot == null) {
            throw notFound("订单不存在");
        }
        if (!storeId.equals(snapshot.getStoreId())) {
            throw forbidden("无权操作其他门店的订单");
        }
        DiningTable table = lockTable(storeId, snapshot.getTableId());
        if (table == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "桌台不存在");
        }
        BizOrder order = lockOrder(storeId, orderId);
        if (!Integer.valueOf(OrderStatus.PENDING.getCode()).equals(order.getStatus())) {
            throw orderNotAllowed(order, "取消");
        }
        int rows = orderMapper.update(null, new LambdaUpdateWrapper<BizOrder>()
                .eq(BizOrder::getId, orderId)
                .eq(BizOrder::getStoreId, storeId)
                .eq(BizOrder::getStatus, OrderStatus.PENDING.getCode())
                .set(BizOrder::getStatus, OrderStatus.CANCELLED.getCode()));
        if (rows == 0) {
            throw orderNotAllowed(reloadOrder(orderId), "取消");
        }
        List<OrderItem> items = itemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, orderId)
                .eq(OrderItem::getStoreId, storeId));
        int restored = 0;
        for (OrderItem item : items) {
            int changed = itemMapper.update(null, new LambdaUpdateWrapper<OrderItem>()
                    .eq(OrderItem::getId, item.getId())
                    .eq(OrderItem::getOrderId, orderId)
                    .eq(OrderItem::getStoreId, storeId)
                    .ne(OrderItem::getStatus, OrderItem.STATUS_REFUNDED)
                    .set(OrderItem::getStatus, OrderItem.STATUS_REFUNDED));
            if (changed > 0) {
                orderService.releaseStock(storeId, item.getSkuId(), item.getQuantity(),
                        "取消订单 " + order.getOrderNo() + " " + itemLabel(item));
                restored++;
            }
        }
        boolean tableBack = false;
        long unpaid = orderMapper.selectCount(new LambdaQueryWrapper<BizOrder>()
                .eq(BizOrder::getStoreId, storeId)
                .eq(BizOrder::getTableId, table.getId())
                .in(BizOrder::getStatus, OrderStatus.PENDING.getCode(),
                        OrderStatus.COOKING.getCode(), OrderStatus.READY.getCode()));
        if (unpaid == 0 && Integer.valueOf(DiningTableStatus.ORDERED.getCode()).equals(table.getStatus())) {
            int tableRows = tableMapper.update(null, new LambdaUpdateWrapper<DiningTable>()
                    .eq(DiningTable::getId, table.getId())
                    .eq(DiningTable::getStoreId, storeId)
                    .eq(DiningTable::getStatus, DiningTableStatus.ORDERED.getCode())
                    .set(DiningTable::getStatus, DiningTableStatus.OPENED.getCode()));
            tableBack = tableRows > 0;
        }
        operationLog.record(user, ACTION_CANCEL, OperationLogService.OBJECT_ORDER, orderId,
                "订单 " + order.getOrderNo() + " 0→4，回补明细 " + restored + " 行"
                        + (tableBack ? "，桌台 " + table.getTableNo() + " 2→1" : "，桌台不变")
                        + "，取消原因=" + cancelReason);
        pushService.pushOrderCancelAfterCommit(storeId, order.getOrderNo(), cancelReason);
        if (tableBack) {
            pushService.pushTableStatusAfterCommit(storeId, table.getId(), DiningTableStatus.OPENED.getCode());
        }
        log.info("整单取消 storeId={} orderNo={} restored={} tableBack={}",
                storeId, order.getOrderNo(), restored, tableBack);
    }

    // ------------------------------------------------------------------ 内部：执行退款

    /** 逐条明细条件更新 → rows=1 才回补；会员储值单回补余额；全部无效明细时订单 3→5，否则同状态推送让端上重拉。 */
    private void executeRefund(LoginUser operator, BizOrder order, Map<Long, BigDecimal> alloc, String refundNo) {
        Long storeId = order.getStoreId();
        for (Map.Entry<Long, BigDecimal> entry : alloc.entrySet()) {
            OrderItem item = itemMapper.selectById(entry.getKey());
            if (item == null || !order.getId().equals(item.getOrderId())
                    || !storeId.equals(item.getStoreId())) {
                throw new BizException(ErrorCode.ERROR, "退款明细与订单不匹配");
            }
            int rows = itemMapper.update(null, new LambdaUpdateWrapper<OrderItem>()
                    .eq(OrderItem::getId, item.getId())
                    .eq(OrderItem::getOrderId, order.getId())
                    .eq(OrderItem::getStoreId, storeId)
                    .ne(OrderItem::getStatus, OrderItem.STATUS_REFUNDED)
                    .set(OrderItem::getStatus, OrderItem.STATUS_REFUNDED));
            if (rows == 0) {
                throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                        "该明细当前为「已退」，不允许退款");
            }
            orderService.releaseStock(storeId, item.getSkuId(), item.getQuantity(),
                    "退款 " + order.getOrderNo() + " " + itemLabel(item));
        }
        // 会员储值单（I-24）：库存回补之后回补会员余额；按 PAY 流水定位会员，查不到 5000 回滚
        PaymentRecord paid = paidRecord(storeId, order.getId());
        if (paid != null && Integer.valueOf(PaymentMethod.MEMBER_BALANCE.getCode()).equals(paid.getMethod())) {
            BigDecimal refundAmount = alloc.values().stream()
                    .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
            posMemberService.refund(operator, order, refundAmount, refundNo);
        }
        long active = itemMapper.selectCount(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, order.getId())
                .ne(OrderItem::getStatus, OrderItem.STATUS_REFUNDED));
        if (active == 0) {
            int rows = orderMapper.update(null, new LambdaUpdateWrapper<BizOrder>()
                    .eq(BizOrder::getId, order.getId())
                    .eq(BizOrder::getStoreId, storeId)
                    .eq(BizOrder::getStatus, OrderStatus.SETTLED.getCode())
                    .set(BizOrder::getStatus, OrderStatus.REFUNDED.getCode()));
            if (rows == 0) {
                throw orderNotAllowed(reloadOrder(order.getId()), "退款");
            }
            pushService.pushOrderStatusAfterCommit(storeId, order.getOrderNo(),
                    OrderStatus.SETTLED.getCode(), OrderStatus.REFUNDED.getCode());
            return;
        }
        // 单品部分退款：订单仍 3，推同状态信号让 POS / KDS 重拉（不改 I-08 六 type）
        pushService.pushOrderStatusAfterCommit(storeId, order.getOrderNo(),
                OrderStatus.SETTLED.getCode(), OrderStatus.SETTLED.getCode());
    }

    // ------------------------------------------------------------------ 内部：金额分摊

    /**
     * 逐条分摊：{@code HALF_UP(item.amount × pay / total, 2)}；
     * 覆盖全部有效明细时最后一行用剩余可退额兜底，保证总额等于 {@code pay_amount − 已退}。
     */
    private Map<Long, BigDecimal> allocate(List<OrderItem> targets, BigDecimal total, BigDecimal pay,
                                           BigDecimal remaining, boolean coversAll) {
        Map<Long, BigDecimal> alloc = new LinkedHashMap<>();
        BigDecimal assigned = BigDecimal.ZERO;
        for (int i = 0; i < targets.size(); i++) {
            OrderItem item = targets.get(i);
            boolean last = i == targets.size() - 1;
            BigDecimal share;
            if (last && coversAll) {
                share = remaining.subtract(assigned);
            } else {
                share = money(item.getAmount()).multiply(pay)
                        .divide(total, 2, RoundingMode.HALF_UP);
            }
            BigDecimal cap = remaining.subtract(assigned);
            if (share.compareTo(cap) > 0) {
                share = cap;
            }
            if (share.signum() < 0) {
                share = BigDecimal.ZERO;
            }
            alloc.put(item.getId(), share.setScale(2, RoundingMode.HALF_UP));
            assigned = assigned.add(share);
        }
        return alloc;
    }

    /** 该订单「已通过」退款合计（对账口径只认 audit_status=1）。 */
    private BigDecimal approvedRefunded(Long storeId, Long orderId) {
        return refundMapper.selectList(new LambdaQueryWrapper<RefundRecord>()
                        .eq(RefundRecord::getStoreId, storeId)
                        .eq(RefundRecord::getOrderId, orderId)
                        .eq(RefundRecord::getAuditStatus, RefundAuditStatus.APPROVED.getCode()))
                .stream()
                .map(record -> money(record.getAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    // ------------------------------------------------------------------ 内部：查询与校验

    private List<OrderItem> selectItems(Long storeId, Long orderId, List<Long> itemIds, List<OrderItem> active) {
        Set<Long> ids = itemIds.stream().filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (ids.isEmpty()) {
            throw param("单品退款必须选择明细");
        }
        Map<Long, OrderItem> all = itemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, orderId)
                        .eq(OrderItem::getStoreId, storeId))
                .stream().collect(Collectors.toMap(OrderItem::getId, item -> item, (a, b) -> a));
        for (Long id : ids) {
            OrderItem item = all.get(id);
            if (item == null) {
                throw notFound("订单明细不存在");
            }
            if (Integer.valueOf(OrderItem.STATUS_REFUNDED).equals(item.getStatus())) {
                throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                        "该明细当前为「已退」，不允许退款");
            }
        }
        return active.stream().filter(item -> ids.contains(item.getId())).toList();
    }

    private List<OrderItem> activeItems(Long orderId) {
        return itemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, orderId)
                .ne(OrderItem::getStatus, OrderItem.STATUS_REFUNDED)
                .orderByAsc(OrderItem::getId));
    }

    private List<RefundItem> refundItems(Long refundId) {
        return refundItemMapper.selectList(new LambdaQueryWrapper<RefundItem>()
                .eq(RefundItem::getRefundId, refundId)
                .orderByAsc(RefundItem::getId));
    }

    private PaymentRecord paidRecord(Long storeId, Long orderId) {
        return paymentMapper.selectOne(new LambdaQueryWrapper<PaymentRecord>()
                .eq(PaymentRecord::getStoreId, storeId)
                .eq(PaymentRecord::getOrderId, orderId)
                .eq(PaymentRecord::getStatus, PaymentStatus.PAID.getCode())
                .orderByDesc(PaymentRecord::getId)
                .last("LIMIT 1"));
    }

    private List<RefundVO> toVOs(List<RefundRecord> records) {
        if (records.isEmpty()) {
            return List.of();
        }
        List<Long> refundIds = records.stream().map(RefundRecord::getId).toList();
        Map<Long, List<RefundItem>> itemMap = refundItemMapper.selectList(
                        new LambdaQueryWrapper<RefundItem>()
                                .in(RefundItem::getRefundId, refundIds)
                                .orderByAsc(RefundItem::getId))
                .stream().collect(Collectors.groupingBy(RefundItem::getRefundId, LinkedHashMap::new,
                        Collectors.toList()));
        Set<Long> orderItemIds = itemMap.values().stream().flatMap(List::stream)
                .map(RefundItem::getOrderItemId).collect(Collectors.toSet());
        Map<Long, OrderItem> orderItems = orderItemIds.isEmpty() ? Map.of()
                : itemMapper.selectBatchIds(orderItemIds).stream()
                .collect(Collectors.toMap(OrderItem::getId, item -> item, (a, b) -> a));
        List<RefundVO> result = new ArrayList<>(records.size());
        for (RefundRecord record : records) {
            List<RefundItemVO> items = itemMap.getOrDefault(record.getId(), List.of()).stream()
                    .map(refundItem -> {
                        OrderItem item = orderItems.get(refundItem.getOrderItemId());
                        return new RefundItemVO(refundItem.getOrderItemId(),
                                item == null ? "" : item.getDishName(),
                                item == null || item.getSkuName() == null ? "" : item.getSkuName(),
                                item == null ? 0 : item.getQuantity(),
                                money(refundItem.getAmount()));
                    })
                    .toList();
            result.add(new RefundVO(record.getId(), record.getRefundNo(), record.getOrderId(),
                    record.getOrderNo(), record.getRefundType(), RefundType.labelOf(record.getRefundType()),
                    money(record.getAmount()), record.getReason() == null ? "" : record.getReason(),
                    record.getAuditStatus(), RefundAuditStatus.labelOf(record.getAuditStatus()),
                    record.getAuditRemark() == null ? "" : record.getAuditRemark(),
                    record.getApplyUserId(), record.getAuditUserId(), record.getAuditAt(),
                    record.getCreatedAt(), items));
        }
        return result;
    }

    private RefundRecord requireRefund(Long storeId, Long refundId) {
        RefundRecord record = refundMapper.selectById(refundId);
        if (record == null) {
            throw notFound("退款单不存在");
        }
        if (!storeId.equals(record.getStoreId())) {
            throw forbidden("无权操作其他门店的退款单");
        }
        return record;
    }

    private BizOrder lockOrder(Long storeId, Long orderId) {
        BizOrder order = orderMapper.selectOne(new LambdaQueryWrapper<BizOrder>()
                .eq(BizOrder::getId, orderId)
                .eq(BizOrder::getStoreId, storeId)
                .last("FOR UPDATE"));
        if (order != null) {
            return order;
        }
        BizOrder existing = orderMapper.selectById(orderId);
        if (existing == null) {
            throw notFound("订单不存在");
        }
        throw forbidden("无权操作其他门店的订单");
    }

    private DiningTable lockTable(Long storeId, Long tableId) {
        return tableMapper.selectOne(new LambdaQueryWrapper<DiningTable>()
                .eq(DiningTable::getId, tableId)
                .eq(DiningTable::getStoreId, storeId)
                .last("FOR UPDATE"));
    }

    private BizOrder reloadOrder(Long orderId) {
        return orderMapper.selectById(orderId);
    }

    private Long requireStore(LoginUser user) {
        Long storeId = user == null ? null : user.getStoreId();
        if (storeId == null || storeId <= 0) {
            throw forbidden("POS 是门店端，请使用门店账号");
        }
        return storeId;
    }

    // ------------------------------------------------------------------ 内部：退款单号与工具

    /** 退款单号：RFD + 毫秒时间戳 + 4 位随机；uk_refund_no 兜底，撞号重试一次。 */
    private String nextRefundNo() {
        return "RFD" + System.currentTimeMillis()
                + String.format("%04d", ThreadLocalRandom.current().nextInt(10_000));
    }

    private void insertRefund(RefundRecord record) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                refundMapper.insert(record);
                return;
            } catch (DuplicateKeyException e) {
                log.warn("退款单号撞号，重试 refundNo={} attempt={}", record.getRefundNo(), attempt + 1);
                record.setId(null);
                record.setRefundNo(nextRefundNo());
            }
        }
        throw new BizException(ErrorCode.ERROR, "退款单号生成失败，请重试");
    }

    private void insertRefundItems(RefundRecord record, Map<Long, BigDecimal> alloc) {
        LocalDateTime now = LocalDateTime.now();
        for (Map.Entry<Long, BigDecimal> entry : alloc.entrySet()) {
            RefundItem item = new RefundItem();
            item.setRefundId(record.getId());
            item.setOrderItemId(entry.getKey());
            item.setStoreId(record.getStoreId());
            item.setAmount(entry.getValue());
            item.setCreatedAt(now);
            item.setUpdatedAt(now);
            refundItemMapper.insert(item);
        }
    }

    private BizException refundNotAllowed(Long refundId, Long storeId) {
        RefundRecord current = refundMapper.selectById(refundId);
        if (current == null) {
            return notFound("退款单不存在");
        }
        if (!storeId.equals(current.getStoreId())) {
            return forbidden("无权操作其他门店的退款单");
        }
        return new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                "退款单当前为「" + RefundAuditStatus.labelOf(current.getAuditStatus()) + "」，不允许审核");
    }

    private BizException orderNotAllowed(BizOrder order, String action) {
        String label = order == null ? "不存在" : OrderStatus.labelOf(order.getStatus());
        return new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                "订单当前为「" + label + "」，不允许" + action);
    }

    private BizException param(String message) {
        return new BizException(ErrorCode.PARAM_ERROR, message);
    }

    private BizException notFound(String message) {
        return new BizException(ErrorCode.NOT_FOUND, message);
    }

    private BizException forbidden(String message) {
        return new BizException(ErrorCode.FORBIDDEN, message);
    }

    private Long userId(LoginUser user) {
        return user == null || user.getUserId() == null ? 0L : user.getUserId();
    }

    private String displayName(LoginUser user) {
        if (user == null) {
            return "未知";
        }
        if (user.getRealName() != null && !user.getRealName().isBlank()) {
            return user.getRealName();
        }
        return user.getUsername() == null ? "未知" : user.getUsername();
    }

    private String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private String itemLabel(OrderItem item) {
        String skuName = item.getSkuName() == null ? "" : item.getSkuName();
        return skuName.isBlank() ? item.getDishName() : item.getDishName() + "/" + skuName;
    }

    private BigDecimal money(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value).setScale(2, RoundingMode.HALF_UP);
    }
}