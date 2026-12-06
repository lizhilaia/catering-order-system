package com.catering.common;

import lombok.Getter;

/**
 * 支付状态，与 sql/schema.sql 里 {@code payment_record.status} 的注释逐字一致：
 * 0 待支付、1 已支付、2 已关闭。
 * <p>
 * 对账口径（README 7.20.7 同步登记）：<b>只统计 status=1</b>；
 * status=2 的记录保留用于追溯（切换支付方式 / 现金结算后旧模拟单被关闭），不删除、不改金额。
 */
@Getter
public enum PaymentStatus {

    PENDING(0, "待支付"),
    PAID(1, "已支付"),
    CLOSED(2, "已关闭");

    private final int code;
    private final String label;

    PaymentStatus(int code, String label) {
        this.code = code;
        this.label = label;
    }

    public static PaymentStatus of(Integer code) {
        if (code == null) {
            return null;
        }
        for (PaymentStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        return null;
    }

    public static String labelOf(Integer code) {
        PaymentStatus status = of(code);
        return status == null ? "未知" : status.label;
    }
}