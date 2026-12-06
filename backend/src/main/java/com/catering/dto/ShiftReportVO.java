package com.catering.dto;

import java.util.List;

/**
 * 交班报表（I-14）：班次信息 + 按支付方式分类汇总 + 核对结果。
 * 交班接口与报表接口返回同一结构，前端只渲染不推导。
 */
public record ShiftReportVO(
        ShiftVO shift,
        List<PaymentMethodTotal> methods,
        ShiftCheck check
) {
}