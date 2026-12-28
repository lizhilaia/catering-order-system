package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.PaymentMethod;
import com.catering.common.PaymentStatus;
import com.catering.common.RefundAuditStatus;
import com.catering.common.ShiftStatus;
import com.catering.dto.PaymentMethodTotal;
import com.catering.dto.ShiftCheck;
import com.catering.dto.ShiftReportVO;
import com.catering.dto.ShiftVO;
import com.catering.entity.BizOrder;
import com.catering.entity.PaymentRecord;
import com.catering.entity.RefundRecord;
import com.catering.entity.ShiftRecord;
import com.catering.entity.SysUser;
import com.catering.mapper.BizOrderMapper;
import com.catering.mapper.PaymentRecordMapper;
import com.catering.mapper.RefundRecordMapper;
import com.catering.mapper.ShiftRecordMapper;
import com.catering.mapper.SysUserMapper;
import com.catering.security.LoginUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * POS 交班对账（I-14，任务书 P-09、7.5）。
 *
 * <h3>开班</h3>
 * 锁 {@code sys_user} 行后再查再插，保证同一收银员同时只有一个进行中班次
 * （{@code shift_record} 没有该维度的唯一键，不能靠库约束）。
 *
 * <h3>汇总窗口与口径</h3>
 * 窗口 = {@code [start_time, 交班时刻]}：
 * <ul>
 *   <li>{@code cash_amount} = 窗口内已支付、method=3 的金额；{@code online_amount} = method ∈ {1,2,4}；
 *       method=5（会员储值，I-24）<b>既不计现金也不计线上</b>（储值消费是预收款消耗，不产生当班现金流），
 *       但仍计入 {@code order_count}（已支付记录的 distinct 订单数）；</li>
 *   <li>{@code refund_amount} = 窗口内已通过退款按 {@code audit_at} 归集；</li>
 *   <li>{@code discount_amount} = 窗口内订单（{@code settled_at} 落窗）的优惠合计；</li>
 *   <li>{@code order_count} = 窗口内已支付记录的 distinct 订单数。</li>
 * </ul>
 *
 * <h3>核对</h3>
 * 交班写入后，用<b>独立新事务</b>（{@code REQUIRES_NEW}）重新查库，同窗口同口径再算一次；
 * 差异写 warn 并在报表返回 {@code matched=false} 与两组数值，<b>不让交班失败</b>。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PosShiftService {

    static final String ACTION_OPEN = "开班";
    static final String ACTION_CLOSE = "交班";
    static final String ACTION_PRINT = "打印交班报表";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ShiftRecordMapper shiftMapper;
    private final PaymentRecordMapper paymentMapper;
    private final RefundRecordMapper refundMapper;
    private final BizOrderMapper orderMapper;
    private final SysUserMapper sysUserMapper;
    private final OperationLogService operationLog;
    private final PlatformTransactionManager transactionManager;

    // ------------------------------------------------------------------ 开班

    /** 开班：锁账号行 → 查进行中班次 → 插入。已有进行中班次时 4004。 */
    @Transactional
    public ShiftVO open(LoginUser user) {
        Long storeId = requireStore(user);
        Long cashierId = user.getUserId();
        if (cashierId == null) {
            throw new BizException(ErrorCode.ERROR, "账号信息异常，请重新登录");
        }
        SysUser account = sysUserMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getId, cashierId)
                .last("FOR UPDATE"));
        if (account == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "账号不存在");
        }
        long open = shiftMapper.selectCount(new LambdaQueryWrapper<ShiftRecord>()
                .eq(ShiftRecord::getStoreId, storeId)
                .eq(ShiftRecord::getCashierId, cashierId)
                .eq(ShiftRecord::getStatus, ShiftStatus.OPEN.getCode()));
        if (open > 0) {
            throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                    "当前已有进行中的班次，不允许开班");
        }
        LocalDateTime now = LocalDateTime.now().withNano(0);
        ShiftRecord record = new ShiftRecord();
        record.setShiftNo(nextShiftNo());
        record.setStoreId(storeId);
        record.setCashierId(cashierId);
        record.setStartTime(now);
        record.setCashAmount(BigDecimal.ZERO.setScale(2));
        record.setOnlineAmount(BigDecimal.ZERO.setScale(2));
        record.setRefundAmount(BigDecimal.ZERO.setScale(2));
        record.setDiscountAmount(BigDecimal.ZERO.setScale(2));
        record.setOrderCount(0);
        record.setStatus(ShiftStatus.OPEN.getCode());
        record.setCreatedAt(now);
        record.setUpdatedAt(now);
        insertShift(record);
        operationLog.record(user, ACTION_OPEN, OperationLogService.OBJECT_SHIFT, record.getId(),
                "班次 " + record.getShiftNo() + " 开班，收银员=" + displayName(user)
                        + " 开始时间=" + now.format(TIME));
        log.info("开班 storeId={} cashierId={} shiftNo={}", storeId, cashierId, record.getShiftNo());
        return toVO(record, displayName(user));
    }

    // ------------------------------------------------------------------ 交班

    /** 交班：锁进行中班次 → 汇总落库 → 独立新事务重新查库核对。 */
    @Transactional
    public ShiftReportVO close(LoginUser user) {
        Long storeId = requireStore(user);
        Long cashierId = user.getUserId();
        ShiftRecord record = shiftMapper.selectOne(new LambdaQueryWrapper<ShiftRecord>()
                .eq(ShiftRecord::getStoreId, storeId)
                .eq(ShiftRecord::getCashierId, cashierId)
                .eq(ShiftRecord::getStatus, ShiftStatus.OPEN.getCode())
                .orderByDesc(ShiftRecord::getId)
                .last("LIMIT 1 FOR UPDATE"));
        if (record == null) {
            throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                    "没有进行中的班次，不允许交班");
        }
        LocalDateTime end = LocalDateTime.now().withNano(0);
        Summary summary = summarize(storeId, record.getStartTime(), end);
        int rows = shiftMapper.update(null, new LambdaUpdateWrapper<ShiftRecord>()
                .eq(ShiftRecord::getId, record.getId())
                .eq(ShiftRecord::getStoreId, storeId)
                .eq(ShiftRecord::getStatus, ShiftStatus.OPEN.getCode())
                .set(ShiftRecord::getStatus, ShiftStatus.CLOSED.getCode())
                .set(ShiftRecord::getEndTime, end)
                .set(ShiftRecord::getCashAmount, summary.cash())
                .set(ShiftRecord::getOnlineAmount, summary.online())
                .set(ShiftRecord::getRefundAmount, summary.refund())
                .set(ShiftRecord::getDiscountAmount, summary.discount())
                .set(ShiftRecord::getOrderCount, summary.orderCount()));
        if (rows == 0) {
            throw shiftNotAllowed(record.getId(), storeId);
        }
        record.setStatus(ShiftStatus.CLOSED.getCode());
        record.setEndTime(end);
        record.setCashAmount(summary.cash());
        record.setOnlineAmount(summary.online());
        record.setRefundAmount(summary.refund());
        record.setDiscountAmount(summary.discount());
        record.setOrderCount(summary.orderCount());

        // 交班后独立重新查库（新事务，避开本事务快照），差异只 warn，不影响交班结果
        Summary realtime = summarizeInNewTransaction(storeId, record.getStartTime(), end);
        boolean matched = summary.sameAs(realtime);
        if (!matched) {
            log.warn("交班核对存在差异 storeId={} shiftNo={} 落库={} 实时={}",
                    storeId, record.getShiftNo(), summary, realtime);
        }
        operationLog.record(user, ACTION_CLOSE, OperationLogService.OBJECT_SHIFT, record.getId(),
                "班次 " + record.getShiftNo() + " 交班"
                        + " 现金=" + summary.cash() + " 线上=" + summary.online()
                        + " 退款=" + summary.refund() + " 优惠=" + summary.discount()
                        + " 订单数=" + summary.orderCount()
                        + " 核对=" + (matched ? "一致" : "有差异"));
        log.info("交班 storeId={} shiftNo={} cash={} online={} refund={} discount={} orders={} matched={}",
                storeId, record.getShiftNo(), summary.cash(), summary.online(), summary.refund(),
                summary.discount(), summary.orderCount(), matched);
        return report(record, displayName(user), summary, realtime);
    }

    // ------------------------------------------------------------------ 查询与打印

    /** 当前进行中班次；没有则返回 null（前端据此显示「开班」）。汇总值为实时值。 */
    public ShiftReportVO current(LoginUser user) {
        Long storeId = requireStore(user);
        Long cashierId = user.getUserId();
        ShiftRecord record = shiftMapper.selectOne(new LambdaQueryWrapper<ShiftRecord>()
                .eq(ShiftRecord::getStoreId, storeId)
                .eq(ShiftRecord::getCashierId, cashierId)
                .eq(ShiftRecord::getStatus, ShiftStatus.OPEN.getCode())
                .orderByDesc(ShiftRecord::getId)
                .last("LIMIT 1"));
        if (record == null) {
            return null;
        }
        Summary realtime = summarize(storeId, record.getStartTime(), LocalDateTime.now().withNano(0));
        return report(record, displayName(user), realtime, realtime);
    }

    /** 班次报表（已交班时核对为「落库值 vs 实时值」；进行中时两组都是实时值）。 */
    public ShiftReportVO byId(LoginUser user, Long shiftId) {
        Long storeId = requireStore(user);
        ShiftRecord record = requireShift(storeId, shiftId);
        Summary realtime = summarize(storeId, record.getStartTime(),
                record.getEndTime() == null ? LocalDateTime.now().withNano(0) : record.getEndTime());
        if (Integer.valueOf(ShiftStatus.OPEN.getCode()).equals(record.getStatus())) {
            return report(record, cashierName(record.getCashierId()), realtime, realtime);
        }
        Summary stored = new Summary(money(record.getCashAmount()), money(record.getOnlineAmount()),
                money(record.getRefundAmount()), money(record.getDiscountAmount()),
                record.getOrderCount() == null ? 0 : record.getOrderCount());
        return report(record, cashierName(record.getCashierId()), stored, realtime);
    }

    /**
     * 打印交班报表上报：只接受 I-13 同一套三态（{@link PosReceiptService#RESULTS}），不另写一份。
     * 打印记录 = 前端上报的「已发起打印」，不是出纸凭证；用户取消与硬件失败不可检测。
     */
    @Transactional
    public void printLog(LoginUser user, Long shiftId, String result) {
        Long storeId = requireStore(user);
        ShiftRecord record = requireShift(storeId, shiftId);
        String normalized = result == null ? "" : result.trim().toUpperCase();
        if (!PosReceiptService.RESULTS.contains(normalized)) {
            throw new BizException(ErrorCode.PARAM_ERROR,
                    "打印结果只能是 " + PosReceiptService.RESULT_PRINTED + " / "
                            + PosReceiptService.RESULT_BLOCKED + " / " + PosReceiptService.RESULT_ERROR);
        }
        operationLog.record(user, ACTION_PRINT, OperationLogService.OBJECT_SHIFT, shiftId,
                "班次 " + record.getShiftNo() + " 打印结果=" + normalized
                        + "（前端上报的已发起打印，不是出纸凭证）");
    }

    // ------------------------------------------------------------------ 内部：汇总与核对

    /** 按窗口汇总；只统计已支付支付记录与已通过退款。 */
    private Summary summarize(Long storeId, LocalDateTime start, LocalDateTime end) {
        List<PaymentRecord> payments = paymentMapper.selectList(new LambdaQueryWrapper<PaymentRecord>()
                .eq(PaymentRecord::getStoreId, storeId)
                .eq(PaymentRecord::getStatus, PaymentStatus.PAID.getCode())
                .ge(PaymentRecord::getPaidAt, start)
                .le(PaymentRecord::getPaidAt, end));
        BigDecimal cash = BigDecimal.ZERO;
        BigDecimal online = BigDecimal.ZERO;
        Set<Long> orderIds = new LinkedHashSet<>();
        for (PaymentRecord payment : payments) {
            BigDecimal amount = money(payment.getAmount());
            if (Integer.valueOf(PaymentMethod.CASH.getCode()).equals(payment.getMethod())) {
                cash = cash.add(amount);
            } else if (!Integer.valueOf(PaymentMethod.MEMBER_BALANCE.getCode()).equals(payment.getMethod())) {
                // 会员储值（method=5）不计入现金/线上：预收款消耗不产生当班现金流；但下面仍计入订单量
                online = online.add(amount);
            }
            if (payment.getOrderId() != null) {
                orderIds.add(payment.getOrderId());
            }
        }
        List<RefundRecord> refunds = refundMapper.selectList(new LambdaQueryWrapper<RefundRecord>()
                .eq(RefundRecord::getStoreId, storeId)
                .eq(RefundRecord::getAuditStatus, RefundAuditStatus.APPROVED.getCode())
                .ge(RefundRecord::getAuditAt, start)
                .le(RefundRecord::getAuditAt, end));
        BigDecimal refund = refunds.stream().map(item -> money(item.getAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        List<BizOrder> settled = orderMapper.selectList(new LambdaQueryWrapper<BizOrder>()
                .eq(BizOrder::getStoreId, storeId)
                .ge(BizOrder::getSettledAt, start)
                .le(BizOrder::getSettledAt, end));
        BigDecimal discount = settled.stream().map(order -> money(order.getDiscountAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Summary(money(cash), money(online), money(refund), money(discount), orderIds.size());
    }

    /** 独立新事务重新查库：挂起当前事务，读到的是已提交的最新数据。 */
    private Summary summarizeInNewTransaction(Long storeId, LocalDateTime start, LocalDateTime end) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        template.setReadOnly(true);
        Summary result = template.execute(status -> summarize(storeId, start, end));
        return result == null ? new Summary(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, 0) : result;
    }

    private ShiftReportVO report(ShiftRecord record, String cashierName, Summary stored, Summary realtime) {
        LocalDateTime windowEnd = record.getEndTime() == null
                ? LocalDateTime.now().withNano(0) : record.getEndTime();
        List<PaymentRecord> windowPayments = paymentMapper.selectList(new LambdaQueryWrapper<PaymentRecord>()
                .eq(PaymentRecord::getStoreId, record.getStoreId())
                .eq(PaymentRecord::getStatus, PaymentStatus.PAID.getCode())
                .ge(PaymentRecord::getPaidAt, record.getStartTime())
                .le(PaymentRecord::getPaidAt, windowEnd));
        Map<Integer, BigDecimal> amountByMethod = new LinkedHashMap<>();
        Map<Integer, Integer> countByMethod = new LinkedHashMap<>();
        for (PaymentRecord payment : windowPayments) {
            Integer method = payment.getMethod();
            amountByMethod.merge(method, money(payment.getAmount()), BigDecimal::add);
            countByMethod.merge(method, 1, Integer::sum);
        }
        List<PaymentMethodTotal> methods = new ArrayList<>();
        for (PaymentMethod method : PaymentMethod.values()) {
            methods.add(new PaymentMethodTotal(method.getCode(), method.getLabel(),
                    money(amountByMethod.get(method.getCode())),
                    countByMethod.getOrDefault(method.getCode(), 0)));
        }
        ShiftCheck check = new ShiftCheck(stored.sameAs(realtime),
                stored.cash(), stored.online(), stored.refund(), stored.discount(), stored.orderCount(),
                realtime.cash(), realtime.online(), realtime.refund(), realtime.discount(),
                realtime.orderCount());
        return new ShiftReportVO(toVO(record, cashierName), methods, check);
    }

    // ------------------------------------------------------------------ 内部：实体与工具

    private ShiftRecord requireShift(Long storeId, Long shiftId) {
        ShiftRecord record = shiftMapper.selectById(shiftId);
        if (record == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "班次不存在");
        }
        if (!storeId.equals(record.getStoreId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权操作其他门店的班次");
        }
        return record;
    }

    private ShiftVO toVO(ShiftRecord record, String cashierName) {
        return new ShiftVO(record.getId(), record.getShiftNo(), record.getCashierId(), cashierName,
                record.getStartTime(), record.getEndTime(), money(record.getCashAmount()),
                money(record.getOnlineAmount()), money(record.getRefundAmount()),
                money(record.getDiscountAmount()),
                record.getOrderCount() == null ? 0 : record.getOrderCount(),
                record.getStatus(), ShiftStatus.labelOf(record.getStatus()));
    }

    private String cashierName(Long cashierId) {
        SysUser user = cashierId == null ? null : sysUserMapper.selectRawById(cashierId);
        if (user == null) {
            return "未知";
        }
        if (user.getRealName() != null && !user.getRealName().isBlank()) {
            return user.getRealName();
        }
        return user.getUsername() == null ? "未知" : user.getUsername();
    }

    private Long requireStore(LoginUser user) {
        Long storeId = user == null ? null : user.getStoreId();
        if (storeId == null || storeId <= 0) {
            throw new BizException(ErrorCode.FORBIDDEN, "POS 是门店端，请使用门店账号");
        }
        return storeId;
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

    /** 班次号：SF + 毫秒时间戳 + 4 位随机；uk_shift_no 兜底，撞号重试一次。 */
    private String nextShiftNo() {
        return "SF" + System.currentTimeMillis()
                + String.format("%04d", ThreadLocalRandom.current().nextInt(10_000));
    }

    private void insertShift(ShiftRecord record) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                shiftMapper.insert(record);
                return;
            } catch (DuplicateKeyException e) {
                log.warn("班次号撞号，重试 shiftNo={} attempt={}", record.getShiftNo(), attempt + 1);
                record.setId(null);
                record.setShiftNo(nextShiftNo());
            }
        }
        throw new BizException(ErrorCode.ERROR, "班次号生成失败，请重试");
    }

    private BizException shiftNotAllowed(Long shiftId, Long storeId) {
        ShiftRecord current = shiftMapper.selectById(shiftId);
        if (current == null) {
            return new BizException(ErrorCode.NOT_FOUND, "班次不存在");
        }
        if (!storeId.equals(current.getStoreId())) {
            return new BizException(ErrorCode.FORBIDDEN, "无权操作其他门店的班次");
        }
        return new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                "班次当前为「" + ShiftStatus.labelOf(current.getStatus()) + "」，不允许交班");
    }

    private BigDecimal money(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value).setScale(2, RoundingMode.HALF_UP);
    }

    /** 一次汇总的数值快照；落库值与实时值用同一结构比较。 */
    private record Summary(BigDecimal cash, BigDecimal online, BigDecimal refund, BigDecimal discount,
                           int orderCount) {

        boolean sameAs(Summary other) {
            return other != null
                    && cash.compareTo(other.cash) == 0
                    && online.compareTo(other.online) == 0
                    && refund.compareTo(other.refund) == 0
                    && discount.compareTo(other.discount) == 0
                    && orderCount == other.orderCount;
        }
    }
}