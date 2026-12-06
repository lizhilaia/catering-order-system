package com.catering.dto;

import jakarta.validation.constraints.NotNull;

/** POS 发起结账入参（I-12）：按桌台发起，前置为该桌所有未结账订单都已出餐。 */
public record PosCheckoutRequest(

        @NotNull(message = "桌台不能为空")
        Long tableId
) {
}