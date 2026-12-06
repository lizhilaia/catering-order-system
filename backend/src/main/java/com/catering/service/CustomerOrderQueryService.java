package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.OrderStatus;
import com.catering.dto.CustomerOrderDetailVO;
import com.catering.dto.OrderItemVO;
import com.catering.entity.BizOrder;
import com.catering.entity.OrderItem;
import com.catering.mapper.BizOrderMapper;
import com.catering.mapper.OrderItemMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 顾客端订单查询（I-07）。与下单的 {@link CustomerOrderService} 完全分开：那边是写、要锁要幂等，
 * 这边是纯读，一条 SQL 命中不了就按「订单不存在」收口。
 *
 * <h3>三重校验为什么写在同一条 SQL 里</h3>
 * 规范要求订单号与门店双重校验；这里再追加桌台，是因为访客令牌只绑桌不绑人，
 * 少了 tableId 就能拿同一门店里递增的订单号枚举到别桌的单。三个条件一次比对，
 * 任何一项不命中都返回同一句 4001「订单不存在」——<b>不给「存在但不属于你」这种可枚举的反馈</b>。
 *
 * <h3>不做的事</h3>
 * 不进缓存（订单状态随时会变，缓存 1 秒都会让进度页显示旧状态）；
 * 不返回 id / storeId / tableId / idempotentKey；不推断状态、不给缺失的时间戳凑值。
 */
@Service
@RequiredArgsConstructor
public class CustomerOrderQueryService {

    /** 不存在、跨店、跨桌共用一句话，不区分原因。 */
    static final String ORDER_NOT_FOUND = "订单不存在";

    private final BizOrderMapper orderMapper;
    private final OrderItemMapper itemMapper;

    /**
     * 按订单号查本桌订单。
     *
     * @param orderNo 顾客手里的订单号
     * @param storeId 访客令牌门店，不接受前端传参
     * @param tableId 访客令牌桌台
     */
    public CustomerOrderDetailVO detail(String orderNo, Long storeId, Long tableId) {
        String wanted = orderNo == null ? "" : orderNo.trim();
        if (wanted.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_ERROR, ORDER_NOT_FOUND);
        }
        BizOrder order = orderMapper.selectOne(new LambdaQueryWrapper<BizOrder>()
                .eq(BizOrder::getOrderNo, wanted)
                .eq(BizOrder::getStoreId, storeId)
                .eq(BizOrder::getTableId, tableId));
        if (order == null) {
            throw new BizException(ErrorCode.PARAM_ERROR, ORDER_NOT_FOUND);
        }
        return new CustomerOrderDetailVO(
                order.getOrderNo(),
                order.getTableNo(),
                order.getStatus(),
                OrderStatus.labelOf(order.getStatus()),
                order.getTotalAmount(),
                order.getPayAmount(),
                order.getRemark() == null ? "" : order.getRemark(),
                order.getCreatedAt(),
                order.getAcceptedAt(),
                order.getReadyAt(),
                order.getSettledAt(),
                listItems(order.getId()));
    }

    /** 明细按插入顺序（id 升序）返回，与顾客下单时的加购顺序一致。 */
    public List<OrderItemVO> listItems(Long orderId) {
        return itemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, orderId)
                        .orderByAsc(OrderItem::getId))
                .stream()
                .map(OrderItemVO::from)
                .toList();
    }
}
