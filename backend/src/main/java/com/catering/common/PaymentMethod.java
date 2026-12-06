package com.catering.common;

import lombok.Getter;

/**
 * 支付方式，与 sql/schema.sql 里 {@code payment_record.method} 的注释逐字一致：
 * 1 微信、2 支付宝、3 现金、4 银行卡。
 * <p>
 * 微信/支付宝在本项目里是<b>模拟支付</b>：只生成 {@code payment_record} 与模拟支付单号，
 * 不接任何真实支付通道；现金/银行卡是即时确认。标签的唯一出口在本枚举，前端不另写中文。
 */
@Getter
public enum PaymentMethod {

    WECHAT(1, "微信"),
    ALIPAY(2, "支付宝"),
    CASH(3, "现金"),
    CARD(4, "银行卡");

    private final int code;
    private final String label;

    PaymentMethod(int code, String label) {
        this.code = code;
        this.label = label;
    }

    public static PaymentMethod of(Integer code) {
        if (code == null) {
            return null;
        }
        for (PaymentMethod method : values()) {
            if (method.code == code) {
                return method;
            }
        }
        return null;
    }

    public static String labelOf(Integer code) {
        PaymentMethod method = of(code);
        return method == null ? "未知" : method.label;
    }

    /** 即时支付：收银确认后直接算已支付；其余走模拟支付单 + 轮询。 */
    public boolean isImmediate() {
        return this == CASH || this == CARD;
    }
}