package com.catering.common;

import lombok.Getter;

/**
 * 订单明细状态，与 sql/schema.sql 里 {@code order_item.status} 的注释逐字一致：
 * 0 待制作、1 制作中、2 已出餐、3 已退。
 * <p>
 * <b>与 {@link OrderStatus} 是两套标签，不可互换</b>：整单「已出餐」与明细「已出餐」只是文字巧合，
 * 整单还有「待接单 / 已结账 / 已取消 / 已退款」，明细还有「已退」，混用会把明细状态说成订单状态。
 * I-06 只写 {@code STATUS_PENDING=0}，本枚举是 I-07 查询侧对这些值的唯一解释入口。
 */
@Getter
public enum OrderItemStatus {

    PENDING(0, "待制作"),
    COOKING(1, "制作中"),
    READY(2, "已出餐"),
    REFUNDED(3, "已退");

    private final int code;
    private final String label;

    OrderItemStatus(int code, String label) {
        this.code = code;
        this.label = label;
    }

    public static OrderItemStatus of(Integer code) {
        if (code == null) {
            return null;
        }
        for (OrderItemStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        return null;
    }

    /** 明细标签的唯一出口，未知值给「未知」，不猜。 */
    public static String labelOf(Integer code) {
        OrderItemStatus status = of(code);
        return status == null ? "未知" : status.label;
    }
}
