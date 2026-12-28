package com.catering.common;

import lombok.Getter;

/**
 * 会员余额流水类型，与 {@code sql/schema.sql} 的 {@code member_transaction.type} 注释一致：
 * 1 充值、2 消费、3 退款回补。金额字段恒为正数，方向由类型决定。
 */
@Getter
public enum MemberTransactionType {

    RECHARGE(1, "充值"),
    PAY(2, "消费"),
    REFUND(3, "退款回补");

    private final int code;
    private final String label;

    MemberTransactionType(int code, String label) {
        this.code = code;
        this.label = label;
    }

    public static MemberTransactionType of(Integer code) {
        if (code == null) {
            return null;
        }
        for (MemberTransactionType value : values()) {
            if (value.code == code) {
                return value;
            }
        }
        return null;
    }

    public static String labelOf(Integer code) {
        MemberTransactionType type = of(code);
        return type == null ? "未知" : type.label;
    }
}
