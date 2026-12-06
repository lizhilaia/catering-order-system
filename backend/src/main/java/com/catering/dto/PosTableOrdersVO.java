package com.catering.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * POS 桌台当前订单聚合（I-12）：发起结账与结算页使用。
 * <p>
 * {@code unpaidTotal} = 该桌 status ∈ 0/1/2 订单的 pay_amount 合计，服务端算好后返回，
 * 前端不再自行求和推导；{@code orders} 按 created_at ASC 排列（先开先结）。
 */
public record PosTableOrdersVO(
        Long tableId,
        String tableNo,
        String area,
        Integer tableStatus,
        String tableStatusLabel,
        BigDecimal unpaidTotal,
        List<OrderBrief> orders
) {

    /** 订单摘要：一次批量查明细计数，不做 N+1。 */
    public record OrderBrief(Long id, String orderNo, Integer status, String statusLabel,
                             BigDecimal totalAmount, BigDecimal discountAmount, BigDecimal payAmount,
                             int itemCount, LocalDateTime createdAt) {
    }
}