package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.catering.common.DiningTableStatus;
import com.catering.dto.MessageDTO;
import com.catering.entity.BizOrder;
import com.catering.entity.OrderItem;
import com.catering.mapper.OrderItemMapper;
import com.catering.push.SessionManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

/**
 * 服务端推送封装（任务书 6.3）。
 *
 * <h3>两条硬规矩</h3>
 * <ol>
 *   <li><b>绝不抛异常</b>：推送是旁路，任何失败只记 warn。下单链路在解锁之后调用它，
 *       这里的异常一旦冒出去就会让「下单成功」变成「下单失败」——所以本类内部全部吞掉，
 *       调用方 {@code CustomerOrderService} 还额外包了一层 try/catch（防整颗 bean 坏掉）。</li>
 *   <li><b>执行器线程不碰数据库</b>：消息体（含 NEW_ORDER 的明细清单）在<b>调用线程</b>组装完，
 *       再作为纯字符串投递给门店分组的单线程执行器。</li>
 * </ol>
 *
 * <h3>触发点</h3>
 * {@link #pushNewOrder} ← I-06 下单与 I-12 前台开单提交后；
 * {@link #pushOrderStatus} ← I-09 接单/出餐；I-12 改单/退菜（同状态）与结算（2→3）走
 * {@link #pushOrderStatusAfterCommit}；
 * {@link #pushTableStatus} ← I-11 开台/清台、I-12 发起结账/末单结算，一律经
 * {@link #pushTableStatusAfterCommit} 在提交后调用。
 * {@link #pushOrderCancel} 仍只提供方法：整单取消/退款属 I-14，本轮不提前侵入。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PushService {

    private final SessionManager sessions;
    private final OrderItemMapper itemMapper;

    /** 新订单推送：带订单号、桌号、菜品清单与下单时间（任务书表18）。 */
    public void pushNewOrder(BizOrder order) {
        try {
            if (order == null) {
                return;
            }
            List<OrderItem> items = itemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                    .eq(OrderItem::getOrderId, order.getId())
                    .orderByAsc(OrderItem::getId));
            sessions.sendToStore(order.getStoreId(), MessageDTO.newOrder(order.getStoreId(), order, items));
        } catch (Exception e) {
            log.warn("推送 NEW_ORDER 失败 orderNo={} err={}",
                    order == null ? null : order.getOrderNo(), e.toString());
        }
    }

    /** 订单状态变更：带订单号、原状态与新状态（标签复用 OrderStatus，不新造）。 */
    public void pushOrderStatus(Long storeId, String orderNo, Integer oldStatus, Integer newStatus) {
        try {
            sessions.sendToStore(storeId, MessageDTO.orderStatus(storeId, orderNo, oldStatus, newStatus));
        } catch (Exception e) {
            log.warn("推送 ORDER_STATUS 失败 orderNo={} err={}", orderNo, e.toString());
        }
    }

    /**
     * 订单状态变更的「提交后推送」：与 {@link #pushTableStatusAfterCommit} 同构，
     * 供 I-12 改单（oldStatus = newStatus = 当前状态）与结算（2→3）共用。
     *
     * <p>推送是旁路：失败只 warn，不影响已提交的改单/结算结果，也不补发。
     */
    public void pushOrderStatusAfterCommit(Long storeId, String orderNo, Integer oldStatus, Integer newStatus) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            pushOrderStatus(storeId, orderNo, oldStatus, newStatus);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    pushOrderStatus(storeId, orderNo, oldStatus, newStatus);
                } catch (Exception e) {
                    log.warn("推送 ORDER_STATUS 失败（提交后已吞掉） orderNo={} err={}", orderNo, e.toString());
                }
            }
        });
    }

    /** 桌台状态变更：带桌台主键与状态。 */
    public void pushTableStatus(Long storeId, Long tableId, Integer status) {
        try {
            sessions.sendToStore(storeId, MessageDTO.tableStatus(storeId, tableId, status, tableStatusLabel(status)));
        } catch (Exception e) {
            log.warn("推送 TABLE_STATUS 失败 tableId={} err={}", tableId, e.toString());
        }
    }

    /**
     * 桌台状态变更的「提交后推送」：与 {@code KdsOrderService.pushAfterCommit} 同构——
     * 有事务同步就注册 afterCommit，无事务立即推；回调内吞掉一切异常。
     *
     * <p>推送是旁路：失败只 warn，不影响已提交的开台/清台/下单结果，也不补发（补偿走增量拉取）。
     * 放在本类而不是各调用方，避免 OrderService 与 PosTableService 各抄一份同步样板。
     */
    public void pushTableStatusAfterCommit(Long storeId, Long tableId, Integer status) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            pushTableStatus(storeId, tableId, status);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    pushTableStatus(storeId, tableId, status);
                } catch (Exception e) {
                    // 回调抛异常会让「已提交」变成调用方 500：这里必须再兜一层
                    log.warn("推送 TABLE_STATUS 失败（提交后已吞掉） tableId={} err={}", tableId, e.toString());
                }
            }
        });
    }

    /** 订单取消：带订单号与取消原因。 */
    public void pushOrderCancel(Long storeId, String orderNo, String reason) {
        try {
            sessions.sendToStore(storeId, MessageDTO.orderCancel(storeId, orderNo, reason));
        } catch (Exception e) {
            log.warn("推送 ORDER_CANCEL 失败 orderNo={} err={}", orderNo, e.toString());
        }
    }

    /**
     * 订单取消的「提交后推送」：与 {@link #pushOrderStatusAfterCommit} 同构。
     *
     * <p>整单取消（0→4）必须推 {@code ORDER_CANCEL}（I-08 六 type 之一，带取消原因），
     * 而不是 {@code ORDER_STATUS}；推送失败只 warn，不影响已提交的取消结果，也不补发。
     */
    public void pushOrderCancelAfterCommit(Long storeId, String orderNo, String reason) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            pushOrderCancel(storeId, orderNo, reason);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    pushOrderCancel(storeId, orderNo, reason);
                } catch (Exception e) {
                    // 回调抛异常会让「已提交」变成调用方 500：这里必须再兜一层
                    log.warn("推送 ORDER_CANCEL 失败（提交后已吞掉） orderNo={} err={}", orderNo, e.toString());
                }
            }
        });
    }

    /** 桌台状态标签取自 DiningTableStatus，不在本类另写一份中文。 */
    private String tableStatusLabel(Integer status) {
        if (status == null) {
            return "未知";
        }
        for (DiningTableStatus value : DiningTableStatus.values()) {
            if (value.getCode() == status) {
                return value.getLabel();
            }
        }
        return "未知";
    }
}
