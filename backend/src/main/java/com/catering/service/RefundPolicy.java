package com.catering.service;

import com.catering.security.LoginUser;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 退款阈值口径（I-14，任务书 4.5）。阈值是<b>常量</b>，不按门店/账号配置，也不读库。
 *
 * <h3>收银员直通条件（三条全部满足）</h3>
 * <ol>
 *   <li>本次退款金额 ≤ {@link #DIRECT_AMOUNT_LIMIT}（50.00 元）；</li>
 *   <li>本次退款金额 / 订单 {@code pay_amount} ≤ 30%；</li>
 *   <li>订单 {@code settled_at} 与当前日期是同一自然日（跨日一律审核；{@code settled_at} 为空也按跨日处理）。</li>
 * </ol>
 * 任一条不满足 → 退款单落 {@code audit_status=0} 待审核，订单状态、库存、推送都不变。
 *
 * <p><b>店长及以上不受阈值</b>：店长本身持有 {@code refund:audit}，发起即视同自审直接执行；
 * 操作日志同时记录申请人与审核人（同一人）。
 */
public final class RefundPolicy {

    /** 收银员单笔直通金额上限（元）。 */
    static final BigDecimal DIRECT_AMOUNT_LIMIT = new BigDecimal("50.00");
    /** 收银员单笔直通比例上限（退款额 / 已支付金额）。 */
    static final BigDecimal DIRECT_RATIO_LIMIT = new BigDecimal("0.30");

    private RefundPolicy() {
    }

    /** 店长及以上（非收银员）视为审核人，发起即直通。 */
    public static boolean managerOrAbove(LoginUser user) {
        return !LoginUser.ROLE_CASHIER.equals(user == null ? null : user.getRoleCode());
    }

    /**
     * 是否允许收银员直接执行（店长及以上恒为 true）。
     *
     * @param amount    本次退款金额
     * @param payAmount 订单已支付金额（pay_amount）
     * @param settledAt 订单结账时间
     */
    public static boolean directAllowed(LoginUser user, BigDecimal amount, BigDecimal payAmount,
                                        LocalDateTime settledAt) {
        if (managerOrAbove(user)) {
            return true;
        }
        if (amount == null || amount.signum() <= 0) {
            return false;
        }
        if (settledAt == null || !settledAt.toLocalDate().equals(LocalDate.now())) {
            return false;
        }
        if (amount.compareTo(DIRECT_AMOUNT_LIMIT) > 0) {
            return false;
        }
        if (payAmount == null || payAmount.signum() <= 0) {
            return false;
        }
        BigDecimal ratio = amount.divide(payAmount, 4, RoundingMode.HALF_UP);
        return ratio.compareTo(DIRECT_RATIO_LIMIT) <= 0;
    }

    public static String amountLimitText() {
        return DIRECT_AMOUNT_LIMIT.toPlainString() + " 元";
    }

    public static String ratioLimitText() {
        return DIRECT_RATIO_LIMIT.multiply(BigDecimal.valueOf(100))
                .stripTrailingZeros().toPlainString() + "%";
    }
}