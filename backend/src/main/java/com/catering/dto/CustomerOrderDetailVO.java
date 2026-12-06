package com.catering.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 顾客端订单查询响应（I-07，任务书 6.2 的 {@code GET /api/customer/order/{orderNo}}）。
 * <p>
 * <b>不给的字段比给的多重要</b>：没有 id、storeId、tableId、idempotentKey、操作人——
 * 顾客凭订单号查单，任何内部标识都是在给枚举和越权递工具。
 * <p>
 * 三个时间戳可空：{@code acceptedAt / readyAt / settledAt} 为 null 表示流程尚未走到，
 * 前端按「待到达」灰显。已取消、已退款没有对应时间列，只靠 {@code status/statusLabel} 表达终态，
 * 不用其他字段凑时间。金额只回 totalAmount / payAmount，discountAmount 本轮恒为 0 且与顾客无关。
 *
 * @param orderNo     订单号
 * @param tableNo     桌号快照
 * @param status      订单状态库内值（0–5）
 * @param statusLabel 取自 {@link com.catering.common.OrderStatus}
 * @param totalAmount 菜品合计
 * @param payAmount   应收金额
 * @param remark      整单备注，无为空串
 * @param createdAt   下单时间
 * @param acceptedAt  接单时间，未接单为 null
 * @param readyAt     出餐时间，未出餐为 null
 * @param settledAt   结账时间，未结账为 null
 * @param items       明细快照
 */
public record CustomerOrderDetailVO(
        String orderNo,
        String tableNo,
        Integer status,
        String statusLabel,
        BigDecimal totalAmount,
        BigDecimal payAmount,
        String remark,
        LocalDateTime createdAt,
        LocalDateTime acceptedAt,
        LocalDateTime readyAt,
        LocalDateTime settledAt,
        List<OrderItemVO> items
) {
}
