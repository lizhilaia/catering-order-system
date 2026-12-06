package com.catering.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 班次视图（I-14）：开班、当前班次、报表页共用。
 * <p>
 * 金额全部是服务端按班次窗口汇总后返回，前端不自行求和；{@code statusLabel} 取自 {@code ShiftStatus}。
 * {@code discountAmount} 来自 I-14 新增列 {@code shift_record.discount_amount}。
 */
public record ShiftVO(
        Long id,
        String shiftNo,
        Long cashierId,
        String cashierName,
        LocalDateTime startTime,
        LocalDateTime endTime,
        BigDecimal cashAmount,
        BigDecimal onlineAmount,
        BigDecimal refundAmount,
        BigDecimal discountAmount,
        Integer orderCount,
        Integer status,
        String statusLabel
) {
}