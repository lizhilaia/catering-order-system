package com.catering.dto;

import java.math.BigDecimal;

/**
 * 按支付方式分类的班次汇总（I-14 报表）：method 取 {@code PaymentMethod}，
 * 金额与笔数只统计 {@code payment_record.status=1} 且 {@code paid_at} 落在班次窗口内的记录。
 */
public record PaymentMethodTotal(
        Integer method,
        String methodLabel,
        BigDecimal amount,
        int count
) {
}