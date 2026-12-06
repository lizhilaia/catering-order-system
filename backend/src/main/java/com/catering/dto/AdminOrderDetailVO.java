package com.catering.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 后台订单详情（I-07）。比列表行多出备注、优惠与三个流转时间，明细与顾客端同形状。
 * <p>
 * 只给 {@code storeId}、不给门店名：列表已按门店筛选，抽屉里再拼一次门店名要额外查库，
 * 而门店名在页面上由筛选器的选中值提供，服务端不重复搬运。
 *
 * @param id            订单主键
 * @param orderNo       订单号
 * @param storeId       门店标识（归属校验已按令牌放行或 403）
 * @param tableNo       桌号快照
 * @param guestCount    就餐人数
 * @param source        来源库内值
 * @param sourceLabel   取自 {@link com.catering.common.OrderSource}
 * @param status        订单状态库内值
 * @param statusLabel   取自 {@link com.catering.common.OrderStatus}
 * @param totalAmount   菜品合计
 * @param discountAmount 优惠金额（I-06 恒为 0，优惠属 I-12）
 * @param payAmount     应收金额
 * @param remark        整单备注
 * @param createdAt     下单时间
 * @param acceptedAt    接单时间，未接单为 null
 * @param readyAt       出餐时间，未出餐为 null
 * @param settledAt     结账时间，未结账为 null
 * @param items         明细快照
 */
public record AdminOrderDetailVO(
        Long id,
        String orderNo,
        Long storeId,
        String tableNo,
        Integer guestCount,
        Integer source,
        String sourceLabel,
        Integer status,
        String statusLabel,
        BigDecimal totalAmount,
        BigDecimal discountAmount,
        BigDecimal payAmount,
        String remark,
        LocalDateTime createdAt,
        LocalDateTime acceptedAt,
        LocalDateTime readyAt,
        LocalDateTime settledAt,
        List<OrderItemVO> items
) {
}
