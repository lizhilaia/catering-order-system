package com.catering.dto;

import com.catering.common.OrderStatus;
import com.catering.entity.BizOrder;
import com.catering.entity.OrderItem;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 后厨看板卡片（I-09）。
 *
 * <h3>字段口径</h3>
 * <ul>
 *   <li>{@code statusLabel} 一律取自 {@link OrderStatus}，前端不推断；模板里不允许出现裸数字。</li>
 *   <li>{@code readyAt} 是前端归档的唯一依据：已出餐且 {@code readyAt + 5 分钟} 已过就移出主区进历史区。</li>
 *   <li>{@code items} 复用 {@link OrderItemVO}：全部是下单时刻的快照，不回查菜品现值。</li>
 *   <li>不带金额与优惠：后厨只关心「做什么、几份、给哪桌」，金额属收银端（I-12）。</li>
 * </ul>
 */
public record KdsOrderVO(
        Long id,
        String orderNo,
        String tableNo,
        Integer status,
        String statusLabel,
        LocalDateTime createdAt,
        LocalDateTime acceptedAt,
        LocalDateTime readyAt,
        String remark,
        List<OrderItemVO> items
) {

    /** 订单实体 + 明细 → 卡片。明细顺序按 id 升序，与落库顺序一致。 */
    public static KdsOrderVO of(BizOrder order, List<OrderItem> items) {
        return new KdsOrderVO(
                order.getId(),
                order.getOrderNo(),
                order.getTableNo(),
                order.getStatus(),
                OrderStatus.labelOf(order.getStatus()),
                order.getCreatedAt(),
                order.getAcceptedAt(),
                order.getReadyAt(),
                order.getRemark() == null ? "" : order.getRemark(),
                items.stream().map(OrderItemVO::from).toList());
    }
}