package com.catering.service;

import com.catering.security.LoginUser;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * POS 优惠口径（I-12，任务书 P-05）。所有阈值是<b>常量</b>，不按门店/账号配置，也不读库。
 *
 * <h3>三类优惠的权限口径</h3>
 * <ul>
 *   <li><b>整单折扣</b>：所有收银角色可用，但折扣率受角色上限约束（CASHIER 10%、MANAGER 30%）；</li>
 *   <li><b>单品赠送</b>：仅 MANAGER 及以上可用（收银员整单赠送 → 403）；赠送金额计入折扣总额，
 *       仍受角色上限约束，不能借赠送绕过 10%；</li>
 *   <li><b>抹零</b>：所有收银角色可用，差额 ≤ 1.00 元，且计入折扣总额。</li>
 * </ul>
 *
 * <h3>计算顺序（不重复优惠）</h3>
 * <ol>
 *   <li>先剔除赠送行，得到折扣基数 = 明细合计 − 赠送金额；</li>
 *   <li>对基数应用整单折扣率：{@code rateDiscount = 基数 × (1 - rate)}，HALF_UP 2 位；</li>
 *   <li>最后抹零：把应付向下取整到元，差额并入折扣；</li>
 *   <li>{@code discount = 明细合计 - pay}，保证 {@code total - discount = pay} 恒等。</li>
 * </ol>
 * HQ_ADMIN 上限 50% 仅登记：POS 对总部账号 403，不可达。
 */
public final class PosDiscountPolicy {

    /** 收银员折扣上限（折扣总额 / 明细合计）。 */
    static final BigDecimal CASHIER_LIMIT = new BigDecimal("0.10");
    /** 店长折扣上限。 */
    static final BigDecimal MANAGER_LIMIT = new BigDecimal("0.30");
    /** 总部上限，仅登记（POS 403 不可达）。 */
    static final BigDecimal HQ_LIMIT = new BigDecimal("0.50");
    /** 抹零上限（元）。 */
    static final BigDecimal MAX_ROUND_OFF = new BigDecimal("1.00");

    private PosDiscountPolicy() {
    }

    /** 按角色取折扣上限；未知角色按收银员处理（保守）。 */
    public static BigDecimal limitOf(LoginUser user) {
        String role = user == null ? null : user.getRoleCode();
        if (LoginUser.ROLE_HQ_ADMIN.equals(role)) {
            return HQ_LIMIT;
        }
        if (LoginUser.ROLE_MANAGER.equals(role)) {
            return MANAGER_LIMIT;
        }
        return CASHIER_LIMIT;
    }

    /** 赠送仅店长及以上；收银员一律拒绝。 */
    public static boolean giftAllowed(LoginUser user) {
        return !LoginUser.ROLE_CASHIER.equals(user == null ? null : user.getRoleCode());
    }

    /** 上限的可读百分比，例如 0.10 → "10%"。 */
    public static String percentText(BigDecimal limit) {
        return limit.multiply(BigDecimal.valueOf(100)).stripTrailingZeros().toPlainString() + "%";
    }

    /** 折扣总额是否在上限内；total=0 时只允许 0 折扣。 */
    public static boolean withinLimit(BigDecimal discount, BigDecimal total, BigDecimal limit) {
        if (total == null || total.signum() <= 0) {
            return discount == null || discount.signum() <= 0;
        }
        BigDecimal allowed = total.multiply(limit).setScale(2, RoundingMode.HALF_UP);
        return discount.compareTo(allowed) <= 0;
    }

    public static BigDecimal maxRoundOff() {
        return MAX_ROUND_OFF;
    }
}