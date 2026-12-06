package com.catering.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 退款单视图（I-14）：申请、待审核列表、订单退款记录三处共用。
 * <p>
 * {@code auditStatusLabel} 取自 {@code RefundAuditStatus}，前端不推导；
 * {@code items} 是 {@code refund_item} 的逐行金额，∑ 等于 {@code amount}。
 */
public record RefundVO(
        Long id,
        String refundNo,
        Long orderId,
        String orderNo,
        Integer refundType,
        String refundTypeLabel,
        BigDecimal amount,
        String reason,
        Integer auditStatus,
        String auditStatusLabel,
        String auditRemark,
        Long applyUserId,
        Long auditUserId,
        LocalDateTime auditAt,
        LocalDateTime createdAt,
        List<RefundItemVO> items
) {
}