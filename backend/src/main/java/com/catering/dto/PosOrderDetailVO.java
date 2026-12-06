package com.catering.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * POS 订单详情（I-12）：开单、改单、结算三个页面共用。
 * <p>
 * 金额全部由服务端重算后返回；{@code statusLabel} 取自 OrderStatus，
 * 明细 {@code statusLabel} 取自 OrderItemStatus，前端只渲染不推导。
 */
public record PosOrderDetailVO(
        Long id,
        String orderNo,
        Long tableId,
        String tableNo,
        Integer source,
        Integer status,
        String statusLabel,
        BigDecimal totalAmount,
        BigDecimal discountAmount,
        BigDecimal payAmount,
        String remark,
        LocalDateTime createdAt,
        LocalDateTime settledAt,
        List<PosOrderItemVO> items
) {
}