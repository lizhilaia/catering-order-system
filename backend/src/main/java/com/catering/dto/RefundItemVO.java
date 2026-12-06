package com.catering.dto;

import java.math.BigDecimal;

/**
 * 退款明细行（I-14）：来自 {@code refund_item} + 订单明细快照，只读展示。
 * <p>
 * 金额是该明细分摊到的退款额（整单退款也逐行分摊），{@code Σ amount = refund_record.amount}。
 */
public record RefundItemVO(
        Long orderItemId,
        String dishName,
        String skuName,
        Integer quantity,
        BigDecimal amount
) {
}