package com.catering.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 后台订单列表行（I-07）。字段与页面数据列、CSV 导出列一一对应，不多给：
 * 页面列 = 订单号、桌台、来源、金额（payAmount）、状态、下单时间；CSV 取同样的六列同序。
 * <p>
 * {@code id} 是后台专属字段，详情接口按 {@code /api/admin/orders/{orderId}} 取数需要它；
 * 顾客端响应体里没有这个字段（两套 VO，不共用形状，避免哪天给顾客漏出内部标识）。
 *
 * @param id          订单主键，仅后台用于打开详情
 * @param orderNo     订单号
 * @param tableNo     桌号快照
 * @param source      来源库内值（1 扫码 2 前台）
 * @param sourceLabel 取自 {@link com.catering.common.OrderSource}
 * @param status      订单状态库内值（0–5）
 * @param statusLabel 取自 {@link com.catering.common.OrderStatus}
 * @param totalAmount 菜品合计
 * @param payAmount   应收金额，页面与导出的「金额」列取这一列
 * @param createdAt   下单时间
 */
public record AdminOrderRowVO(
        Long id,
        String orderNo,
        String tableNo,
        Integer source,
        String sourceLabel,
        Integer status,
        String statusLabel,
        BigDecimal totalAmount,
        BigDecimal payAmount,
        LocalDateTime createdAt
) {
}
