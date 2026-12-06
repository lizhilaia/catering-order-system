package com.catering.dto;

import com.catering.common.OrderItemStatus;
import com.catering.entity.OrderItem;

import java.math.BigDecimal;

/**
 * 订单明细行（I-07 查询侧）。顾客端与后台详情共用同一形状：
 * 全部是下单时刻的<b>快照</b>字段，不回查菜品现值，菜品事后改名改价都不影响这里。
 * <p>
 * 刻意不带 {@code dishId / skuId}：查询页只展示「点了什么」，给出 id 反而鼓励前端拿它去调写接口。
 * 无规格菜品的 {@code skuName} 是空串（库上默认值），由前端渲染成「无规格」。
 *
 * @param dishName   菜品名称快照
 * @param skuName    规格名称快照，无规格为空串
 * @param price      成交单价（基础价 + 规格加价）
 * @param quantity   数量
 * @param amount     小计 = price × quantity
 * @param remark     菜品备注，无为空串
 * @param status     明细状态库内值（0 待制作 1 制作中 2 已出餐 3 已退）
 * @param statusLabel 取自 {@link com.catering.common.OrderItemStatus}，前端不做推断
 */
public record OrderItemVO(
        String dishName,
        String skuName,
        BigDecimal price,
        Integer quantity,
        BigDecimal amount,
        String remark,
        Integer status,
        String statusLabel
) {

    /**
     * 明细快照 → 展示对象的唯一映射口。两端（顾客查询 / 后台详情）都走这里，
     * 状态标签只在 {@link OrderItemStatus} 取一次，不在各自服务里重复写映射。
     */
    public static OrderItemVO from(OrderItem item) {
        return new OrderItemVO(
                item.getDishName(),
                item.getSkuName() == null ? "" : item.getSkuName(),
                item.getPrice(),
                item.getQuantity(),
                item.getAmount(),
                item.getRemark() == null ? "" : item.getRemark(),
                item.getStatus(),
                OrderItemStatus.labelOf(item.getStatus()));
    }
}
