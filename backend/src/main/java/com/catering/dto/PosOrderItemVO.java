package com.catering.dto;

import java.math.BigDecimal;

/**
 * POS 订单明细行（I-12）：比 I-07 的只读明细多出 {@code id/dishId/skuId}，
 * 因为改单、改数量、退菜都要引用明细主键；其余字段仍是下单时刻的快照。
 * <p>
 * {@code statusLabel} 一律取自 {@code OrderItemStatus}，前端不推导、不出现裸数字。
 */
public record PosOrderItemVO(
        Long id,
        Long dishId,
        Long skuId,
        String dishName,
        String skuName,
        BigDecimal price,
        Integer quantity,
        BigDecimal amount,
        String remark,
        Integer status,
        String statusLabel
) {
}