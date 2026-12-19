package com.catering.dto;

import java.time.LocalDateTime;

/** 模拟支付回调结果：只回支付单号、订单号与支付状态，不暴露金额与收银信息。 */
public record PaymentCallbackVO(
        String payNo,
        String orderNo,
        Integer paymentStatus,
        String paymentStatusLabel,
        LocalDateTime paidAt
) {
}
