package com.catering.common;

import lombok.Getter;

/**
 * 退款类型，与 {@code sql/schema.sql} 的 {@code refund_record.refund_type} 注释一致：
 * 1 整单退款、2 单品退款。
 * <p>
 * 整单退款按全部有效明细（{@code order_item.status != 3}）回补并把订单 3→5；
 * 单品退款只回补所选明细，订单保持 3，全部明细退完时才置 5。
 */
@Getter
public enum RefundType {

    WHOLE(1, "整单退款"),
    ITEM(2, "单品退款");

    private final int code;
    private final String label;

    RefundType(int code, String label) {
        this.code = code;
        this.label = label;
    }

    public static RefundType of(Integer code) {
        if (code == null) {
            return null;
        }
        for (RefundType value : values()) {
            if (value.code == code) {
                return value;
            }
        }
        return null;
    }

    public static String labelOf(Integer code) {
        RefundType type = of(code);
        return type == null ? "未知" : type.label;
    }
}