package com.catering.common;

import lombok.Getter;

/**
 * 订单来源，与 sql/schema.sql 里 {@code biz_order.source} 的注释逐字一致：1 扫码、2 前台。
 * <p>
 * I-06 的扫码下单只写 {@link com.catering.entity.BizOrder#SOURCE_QR}，前台开单属 I-12。
 * 后台列表、详情与 CSV 导出的来源标签一律取自本枚举，与 {@link OrderStatus} 同理不散落字符串。
 */
@Getter
public enum OrderSource {

    QR(1, "扫码"),
    COUNTER(2, "前台");

    private final int code;
    private final String label;

    OrderSource(int code, String label) {
        this.code = code;
        this.label = label;
    }

    public static OrderSource of(Integer code) {
        if (code == null) {
            return null;
        }
        for (OrderSource source : values()) {
            if (source.code == code) {
                return source;
            }
        }
        return null;
    }

    /** 来源标签的唯一出口，未知值给「未知」。 */
    public static String labelOf(Integer code) {
        OrderSource source = of(code);
        return source == null ? "未知" : source.label;
    }
}
