package com.catering.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 顾客端下单响应，字段与 I-06 契约一一对应，不多给。
 * <p>
 * 不回菜品明细：I-06 只做「提交成功」这一步，订单跟踪与明细回显属 I-07。
 * status 是库内数字状态（0 待接单），不做前端推断。
 */
public record CustomerOrderVO(
        String orderNo,
        Integer status,
        BigDecimal totalAmount,
        BigDecimal payAmount,
        LocalDateTime createdAt
) {
}
