package com.catering.common;

import lombok.Getter;

/**
 * 订单状态，与 sql/schema.sql 里 {@code biz_order.status} 的注释逐字一致：
 * 0 待接单、1 制作中、2 已出餐、3 已结账、4 已取消、5 已退款。
 * <p>
 * I-07 起，后台列表、详情、CSV 导出与顾客端查询的状态标签<b>一律</b>取自本枚举，不再散落字符串。
 * 本轮只读展示、不写状态：接单与出餐属 I-09，结算属 I-12。
 * <p>
 * 已取消、已退款在表里没有对应时间戳（schema 无 cancelled_at / refunded_at），因此这两个终态只展示状态标签，
 * 不用 created_at 之外的任何字段凑时间。
 */
@Getter
public enum OrderStatus {

    PENDING(0, "待接单"),
    COOKING(1, "制作中"),
    READY(2, "已出餐"),
    SETTLED(3, "已结账"),
    CANCELLED(4, "已取消"),
    REFUNDED(5, "已退款");

    private final int code;
    private final String label;

    OrderStatus(int code, String label) {
        this.code = code;
        this.label = label;
    }

    /** 按库内值反查枚举；null 或清单外的值返回 null，由调用方决定如何处理，不做猜测。 */
    public static OrderStatus of(Integer code) {
        if (code == null) {
            return null;
        }
        for (OrderStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        return null;
    }

    /** 标签的唯一出口。未知值统一给「未知」，避免把脏数据说成某个具体状态。 */
    public static String labelOf(Integer code) {
        OrderStatus status = of(code);
        return status == null ? "未知" : status.label;
    }

    /** 是否为合法筛选值（0–5），供接口参数校验使用。 */
    public static boolean isValid(Integer code) {
        return of(code) != null;
    }

    /** 终态：顾客进度页轮询到这三个状态即可停止。 */
    public boolean isFinal() {
        return this == SETTLED || this == CANCELLED || this == REFUNDED;
    }
}
