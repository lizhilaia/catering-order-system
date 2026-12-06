package com.catering.dto;

import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * POS 退款申请（I-14）。
 *
 * @param orderId    订单主键（必须是本店、已结账 status=3）
 * @param refundType 1 整单退款 2 单品退款
 * @param itemIds    单品退款必填：要退的明细主键；整单退款必须为空
 * @param reason     退款原因（必填）
 */
public record RefundApplyRequest(
        @NotNull(message = "订单不能为空")
        Long orderId,
        @NotNull(message = "退款类型不能为空")
        Integer refundType,
        List<Long> itemIds,
        String reason
) {
}