package com.catering.dto;

/**
 * 桌台最近一张已结账订单（I-13 补打入口用）。
 * <p>
 * 只返回定位需要的三个字段，<b>不返回金额等业务数据</b>；小票正文仍由
 * {@code GET /api/pos/order/{orderId}/receipt} 服务端组装。
 */
public record LastSettledOrderVO(
        Long orderId,
        String orderNo,
        String settledAt
) {
}