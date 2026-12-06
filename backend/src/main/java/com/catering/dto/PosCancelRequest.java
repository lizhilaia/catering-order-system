package com.catering.dto;

import jakarta.validation.constraints.NotNull;

/**
 * POS 整单取消入参（I-14）：只允许订单 0（待接单）→4（已取消）。
 * 门店只从令牌取，不接受 storeId / status。
 */
public record PosCancelRequest(
        @NotNull(message = "订单不能为空")
        Long orderId,
        String reason
) {
}