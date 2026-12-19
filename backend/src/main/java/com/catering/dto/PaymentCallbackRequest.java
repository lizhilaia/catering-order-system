package com.catering.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 模拟支付回调入参：payNo + timestamp（毫秒时间戳）+ sign（HMAC-SHA256 签名）。
 * 签名原文 {@code payNo|timestamp}，密钥为 payment.callback-secret（未单独配置时回退 QR_SIGN_SECRET）。
 */
public record PaymentCallbackRequest(
        @NotBlank(message = "payNo 不能为空")
        String payNo,

        @NotNull(message = "timestamp 不能为空")
        Long timestamp,

        @NotBlank(message = "sign 不能为空")
        String sign
) {
}
