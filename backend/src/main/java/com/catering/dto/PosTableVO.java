package com.catering.dto;

import java.math.BigDecimal;

/**
 * POS 桌台卡片（I-11）。status 同时给出数值、中文名与颜色，前端只读映射、不推导。
 * <p>
 * {@code amount} = 该桌未结账订单（status ∈ 0/1/2 且 deleted=0）的 {@code pay_amount} 合计；
 * 已结账 / 已取消 / 已退款不计入。无未结账订单时为 0.00。
 */
public record PosTableVO(Long id, String tableNo, String area,
                         Integer status, String statusLabel, String statusColor,
                         BigDecimal amount) {
}