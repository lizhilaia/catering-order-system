package com.catering.dto;

import java.math.BigDecimal;

/**
 * 交班核对结果（I-14）。
 * <p>
 * 前半组是交班时写入 {@code shift_record} 的汇总值；后半组是交班后<b>独立重新查库</b>、
 * 同窗口同口径算出的实时值。两者逐项相等时 {@code matched=true}；
 * 不相等只写 warn 并在报表显示差异，<b>不让交班失败</b>（窗口内仍可能有支付落入）。
 */
public record ShiftCheck(
        boolean matched,
        BigDecimal cashAmount,
        BigDecimal onlineAmount,
        BigDecimal refundAmount,
        BigDecimal discountAmount,
        Integer orderCount,
        BigDecimal realtimeCashAmount,
        BigDecimal realtimeOnlineAmount,
        BigDecimal realtimeRefundAmount,
        BigDecimal realtimeDiscountAmount,
        Integer realtimeOrderCount
) {
}