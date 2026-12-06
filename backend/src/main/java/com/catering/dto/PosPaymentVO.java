package com.catering.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * POS 支付记录视图（I-12）。
 * <p>
 * {@code mockContent} 是<b>模拟支付单标识</b>（{@code MOCKPAY:<payNo>}），不含任何真实支付链接；
 * 项目没有二维码图片生成能力（与 I-03 桌台二维码一致，只展示内容文本），
 * README 7.20.5 登记为项目级偏离。
 */
public record PosPaymentVO(
        String payNo,
        Long orderId,
        String orderNo,
        Integer method,
        String methodLabel,
        BigDecimal amount,
        Integer status,
        String statusLabel,
        LocalDateTime paidAt,
        String mockContent
) {
}