package com.catering.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * POS 前台开单入参（I-12）。不含任何金额字段：单价、小计、合计一律服务端重算。
 * <p>
 * 门店不接受入参（只从令牌取）；{@code idempotentKey} 由前端每次提交生成、失败重试复用，
 * 与 uk_order_idempotent 组成幂等的最终防线。
 */
public record PosOpenOrderRequest(

        @NotNull(message = "桌台不能为空")
        Long tableId,

        @NotBlank(message = "幂等键不能为空")
        @Size(max = 64, message = "幂等键不能超过 64 个字符")
        String idempotentKey,

        @NotEmpty(message = "订单明细不能为空")
        @Size(max = 50, message = "一次最多提交 50 行明细")
        @Valid
        List<CustomerOrderCreateRequest.Item> items,

        @Size(max = 255, message = "整单备注不能超过 255 个字符")
        String remark
) {
}