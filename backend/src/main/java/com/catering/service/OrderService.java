package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.catering.common.BizException;
import com.catering.common.DiningTableStatus;
import com.catering.common.ErrorCode;
import com.catering.dto.CustomerOrderCreateRequest;
import com.catering.entity.BizOrder;
import com.catering.entity.DiningTable;
import com.catering.entity.Dish;
import com.catering.entity.DishSku;
import com.catering.entity.OrderItem;
import com.catering.entity.Store;
import com.catering.mapper.BizOrderMapper;
import com.catering.mapper.DiningTableMapper;
import com.catering.mapper.DishMapper;
import com.catering.mapper.DishSkuMapper;
import com.catering.mapper.OrderItemMapper;
import com.catering.mapper.StoreMapper;
import com.catering.security.LoginUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 订单创建的<b>事务核心</b>：校验 → 预扣 → 条件扣减 → 落单 → 写明细 → 桌台置已下单 → 操作日志。
 * <p>
 * 本类只管「一次创建必须原子完成的事」，不碰锁、不碰幂等。锁与幂等（含撞单号重试）在
 * {@link CustomerOrderService}：那两步要在事务之外做，写进来会破坏「提交后才解锁」的时序。
 *
 * <h3>失败时谁来回滚</h3>
 * 订单、明细、桌台状态、库内库存都在这一个事务里，抛异常即整体回滚。
 * Redis 预扣不参与事务，由 {@link #registerRestoreOnRollback} 在 {@code afterCompletion} 里回补——
 * 这一步放在事务内注册，而不是在调用方 catch 里补，才能同时覆盖 4003、撞号、运行时异常三种回滚。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderService {

    private final StoreMapper storeMapper;
    private final DiningTableMapper tableMapper;
    private final DishMapper dishMapper;
    private final DishSkuMapper skuMapper;
    private final BizOrderMapper orderMapper;
    private final OrderItemMapper itemMapper;
    private final StockPreDeductService stockPreDeductService;
    private final OrderNoGenerator orderNoGenerator;
    private final DishCacheEvictor evictor;
    private final OperationLogService operationLog;
    private final PushService pushService;

    /**
     * 创建一张待接单订单（顾客扫码入口，I-06 冻结语义）。
     *
     * @param storeId       门店，由访客令牌确定
     * @param tableId       桌台，由访客令牌确定
     * @param idempotentKey 幂等键，已由编排层去重
     * @param request       明细与备注（金额字段不存在，价格一律重算）
     */
    @Transactional
    public BizOrder create(Long storeId, Long tableId, String idempotentKey, CustomerOrderCreateRequest request) {
        return createInternal(storeId, tableId, idempotentKey, request, BizOrder.SOURCE_QR, null);
    }

    /**
     * 前台开单（I-12）：与扫码下单共用同一事务核心。
     *
     * <p><b>最小重构边界</b>：来源（1 扫码 / 2 前台）与操作日志动作参数化，扫码路径的金额重算、
     * 预扣与条件扣减、幂等键、桌台置 2、失败回滚全部不变；扫码日志文案仍为「扫码下单 …」。
     * 由 {@code OrderCreationTest} 17 条与全量回归守护。
     */
    @Transactional
    public BizOrder createPos(Long storeId, Long tableId, String idempotentKey,
                              CustomerOrderCreateRequest request, LoginUser actor) {
        return createInternal(storeId, tableId, idempotentKey, request, BizOrder.SOURCE_POS, actor);
    }

    private BizOrder createInternal(Long storeId, Long tableId, String idempotentKey,
                                    CustomerOrderCreateRequest request, int source, LoginUser actor) {
        Store store = requireOpenStore(storeId);
        DiningTable table = requireUsableTable(storeId, tableId);

        Map<Long, Dish> dishes = loadDishes(storeId, request.items());
        Map<Long, List<DishSku>> skusByDish = loadActiveSkus(dishes.keySet());

        List<OrderItem> items = new ArrayList<>(request.items().size());
        List<StockPreDeductService.Deduction> deductions = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;

        for (CustomerOrderCreateRequest.Item line : request.items()) {
            Dish dish = dishes.get(line.dishId());
            DishSku sku = resolveSku(dish, skusByDish.getOrDefault(dish.getId(), List.of()), line.skuId());
            BigDecimal price = sku == null ? dish.getPrice() : DishPricing.salePrice(dish, sku);
            BigDecimal amount = price.multiply(BigDecimal.valueOf(line.quantity())).setScale(2, RoundingMode.HALF_UP);
            total = total.add(amount);

            OrderItem item = new OrderItem();
            item.setStoreId(storeId);
            item.setDishId(dish.getId());
            item.setDishName(dish.getDishName());
            item.setSkuId(sku == null ? 0L : sku.getId());
            item.setSkuName(sku == null ? "" : sku.getSkuName());
            item.setPrice(price);
            item.setQuantity(line.quantity());
            item.setAmount(amount);
            item.setRemark(line.remark() == null ? "" : line.remark().trim());
            item.setStatus(OrderItem.STATUS_PENDING);
            items.add(item);

            if (sku != null) {
                deductions.add(new StockPreDeductService.Deduction(sku.getId(), line.quantity(),
                        sku.getStock() == null ? 0 : sku.getStock(),
                        dish.getDishName() + "/" + sku.getSkuName()));
            }
        }

        // 同一规格可能出现多行（分开加购），必须先合并再扣，否则两次检查都按单行数量放行
        List<StockPreDeductService.Deduction> merged = StockPreDeductService.merge(deductions);
        stockPreDeductService.preDeduct(storeId, merged);
        registerRestoreOnRollback(storeId, merged);
        for (StockPreDeductService.Deduction deduction : merged) {
            deductStockInDb(storeId, deduction);
        }

        BizOrder order = newOrder(store, table, idempotentKey, request.remark(), total, source);
        orderMapper.insert(order);
        for (OrderItem item : items) {
            item.setOrderId(order.getId());
            item.setOrderNo(order.getOrderNo());
            itemMapper.insert(item);
        }

        markTableOrdered(storeId, tableId);
        String detail = order.getOrderNo() + " 桌台 " + table.getTableNo()
                + " 明细 " + items.size() + " 行 合计 " + total;
        if (actor == null) {
            operationLog.recordGuest(storeId, "ORDER_CREATE", OperationLogService.OBJECT_ORDER, order.getId(),
                    "扫码下单 " + detail);
        } else {
            operationLog.record(actor, "前台开单", OperationLogService.OBJECT_ORDER, order.getId(),
                    "前台开单 " + detail);
        }
        if (!merged.isEmpty()) {
            // 下单真的动了库存：后台列表里的库存数与 soldOut 会脏，清四类视图键（不动 stock 键）
            evictor.onStockChanged(storeId);
        }
        return order;
    }

    // ------------------------------------------------------------------ 校验

    private Store requireOpenStore(Long storeId) {
        Store store = storeMapper.selectById(storeId);
        if (store == null) {
            throw new BizException(ErrorCode.PARAM_ERROR, GuestTokenService.INVALID_QR);
        }
        if (!Integer.valueOf(1).equals(store.getBusinessStatus())) {
            throw new BizException(ErrorCode.TABLE_UNAVAILABLE, GuestTokenService.STORE_CLOSED);
        }
        return store;
    }

    /** 令牌签发后桌台状态可能已变（例如收银台已发起结账），下单时必须复核，口径与 I-05 完全一致。 */
    private DiningTable requireUsableTable(Long storeId, Long tableId) {
        DiningTable table = tableMapper.selectById(tableId);
        if (table == null || !storeId.equals(table.getStoreId())) {
            throw new BizException(ErrorCode.PARAM_ERROR, GuestTokenService.INVALID_QR);
        }
        if (!GuestTokenService.isTableUsable(table.getStatus())) {
            throw new BizException(ErrorCode.TABLE_UNAVAILABLE, GuestTokenService.TABLE_UNAVAILABLE);
        }
        return table;
    }

    /** 一次批量取菜品：必须本店、上架、未删；任一不满足统一 4001「菜品不存在」，不区分原因。 */
    private Map<Long, Dish> loadDishes(Long storeId, List<CustomerOrderCreateRequest.Item> items) {
        List<Long> dishIds = items.stream().map(CustomerOrderCreateRequest.Item::dishId).distinct().toList();
        Map<Long, Dish> found = dishMapper.selectList(new LambdaQueryWrapper<Dish>()
                        .in(Dish::getId, dishIds)
                        .eq(Dish::getStoreId, storeId)
                        .eq(Dish::getStatus, 1))
                .stream()
                .collect(Collectors.toMap(Dish::getId, dish -> dish, (a, b) -> a, LinkedHashMap::new));
        if (found.size() != dishIds.size()) {
            log.warn("下单包含不可售菜品 storeId={} 请求={} 命中={}", storeId, dishIds, found.keySet());
            throw new BizException(ErrorCode.PARAM_ERROR, "菜品不存在");
        }
        return found;
    }

    private Map<Long, List<DishSku>> loadActiveSkus(java.util.Collection<Long> dishIds) {
        return skuMapper.selectList(new LambdaQueryWrapper<DishSku>()
                        .in(DishSku::getDishId, dishIds)
                        .eq(DishSku::getStatus, 1)
                        .orderByAsc(DishSku::getSortNo)
                        .orderByAsc(DishSku::getId))
                .stream()
                .collect(Collectors.groupingBy(DishSku::getDishId, LinkedHashMap::new, Collectors.toList()));
    }

    /**
     * 规格解析三条规则：
     * <ul>
     *   <li>传了 skuId：必须是该菜品的启用规格，否则 4001「菜品不存在」；</li>
     *   <li>没传 skuId、菜品有多条启用规格：4001「请选择规格」（必选规格未选不得加入购物车）；</li>
     *   <li>没传 skuId、菜品只有一条启用规格或完全没有规格：单规格自动选中，无规格返回 null（按基础价成交）。</li>
     * </ul>
     */
    private DishSku resolveSku(Dish dish, List<DishSku> skus, Long skuId) {
        if (skuId != null) {
            return skus.stream()
                    .filter(sku -> sku.getId().equals(skuId))
                    .findFirst()
                    .orElseThrow(() -> new BizException(ErrorCode.PARAM_ERROR, "菜品不存在"));
        }
        if (skus.isEmpty()) {
            return null;
        }
        if (skus.size() > 1) {
            throw new BizException(ErrorCode.PARAM_ERROR, "请选择规格");
        }
        return skus.get(0);
    }

    // ------------------------------------------------------------------ 库存

    /**
     * 数据库条件扣减。返回 0 行有两种可能，必须复查区分：规格已下架/已删 → 4001，库存不够 → 4003。
     * 直接按 4003 报会把「菜没了」说成「卖完了」，顾客会一直重试。
     */
    private void deductStockInDb(Long storeId, StockPreDeductService.Deduction deduction) {
        int rows = skuMapper.deductStock(storeId, deduction.skuId(), deduction.quantity());
        if (rows > 0) {
            return;
        }
        DishSku sku = skuMapper.selectById(deduction.skuId());
        if (sku == null || !Integer.valueOf(1).equals(sku.getStatus()) || !storeId.equals(sku.getStoreId())) {
            log.warn("条件扣减失败且规格已不可售，按菜品不存在处理 storeId={} skuId={}", storeId, deduction.skuId());
            throw new BizException(ErrorCode.PARAM_ERROR, "菜品不存在");
        }
        log.warn("条件扣减失败，库存不足 storeId={} skuId={} 需要={} 标签={}",
                storeId, deduction.skuId(), deduction.quantity(), deduction.label());
        throw new BizException(ErrorCode.STOCK_NOT_ENOUGH);
    }

    /** 事务回滚（任何原因）时把本次预扣的数量还回 Redis；提交则不动。 */
    private void registerRestoreOnRollback(Long storeId, List<StockPreDeductService.Deduction> deductions) {
        if (deductions.isEmpty()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    stockPreDeductService.restore(storeId, deductions);
                }
            }
        });
    }

    // ------------------------------------------------------------------ 落库

    private BizOrder newOrder(Store store, DiningTable table, String idempotentKey, String remark,
                              BigDecimal total, int source) {
        LocalDateTime now = LocalDateTime.now();
        BizOrder order = new BizOrder();
        order.setOrderNo(orderNoGenerator.next(store.getStoreCode(), LocalDate.now()));
        order.setStoreId(store.getId());
        order.setTableId(table.getId());
        order.setTableNo(table.getTableNo());
        order.setSource(source);
        order.setStatus(BizOrder.STATUS_PENDING);
        order.setGuestCount(1);
        order.setTotalAmount(total);
        order.setDiscountAmount(BigDecimal.ZERO.setScale(2));
        order.setPayAmount(total);
        order.setRemark(remark == null ? "" : remark.trim());
        order.setIdempotentKey(idempotentKey);
        order.setCreatedAt(now);
        order.setUpdatedAt(now);
        return order;
    }

    /**
     * 下单成功后桌台转「已下单」（谁产生谁写，任务书 4.2）。本事务内完成，失败随订单一起回滚。
     *
     * <p>I-11 补一条旁路：桌台状态<b>真的从其它值变成 2</b> 时，注册「提交后」推送 TABLE_STATUS(2)。
     * I-12 收紧为「状态没变就不推」：同桌第二张单（扫码加菜 / 前台同单再开）桌台已是 2，
     * 再推一条 TABLE_STATUS(2) 只会让 KDS / POS 白白整表重拉。用 {@code status <> 2} 的条件更新
     * 取代原来的「无条件置 2」，最终状态不变；影响 0 行且当前确为 2 时直接返回，不推。
     */
    private void markTableOrdered(Long storeId, Long tableId) {
        DiningTable update = new DiningTable();
        update.setId(tableId);
        update.setStatus(DiningTableStatus.ORDERED.getCode());
        int rows = tableMapper.update(update, new LambdaQueryWrapper<DiningTable>()
                .eq(DiningTable::getId, tableId)
                .eq(DiningTable::getStoreId, storeId)
                .ne(DiningTable::getStatus, DiningTableStatus.ORDERED.getCode()));
        if (rows == 0) {
            DiningTable current = tableMapper.selectById(tableId);
            if (current != null && Integer.valueOf(DiningTableStatus.ORDERED.getCode()).equals(current.getStatus())) {
                // 已经是已下单：状态没变化，不推 TABLE_STATUS
                return;
            }
            log.warn("下单成功但桌台状态未更新 storeId={} tableId={}", storeId, tableId);
            return;
        }
        pushService.pushTableStatusAfterCommit(storeId, tableId, DiningTableStatus.ORDERED.getCode());
    }

    // ------------------------------------------------------------------ 改单复用（I-12）

    /**
     * 加菜：复用与 {@link #create} 完全相同的装配、预扣与条件扣减，只把新明细追加到已有订单。
     *
     * <p><b>不单独开事务</b>：由调用方（{@code PosOrderService}）在自己的事务里调用；
     * 预扣回补仍通过 {@link #registerRestoreOnRollback} 绑在同一个事务上，失败一起回滚。
     *
     * @param itemStatus 新明细的状态：订单 0 → 0（待制作）；订单 1 → 1（制作中），避免整单已出餐而明细仍待制作
     * @return 本次追加的明细合计（未含任何优惠）
     */
    public BigDecimal appendItems(Long storeId, Long orderId, String orderNo,
                                  List<CustomerOrderCreateRequest.Item> lines, int itemStatus) {
        Map<Long, Dish> dishes = loadDishes(storeId, lines);
        Map<Long, List<DishSku>> skusByDish = loadActiveSkus(dishes.keySet());

        List<OrderItem> items = new ArrayList<>(lines.size());
        List<StockPreDeductService.Deduction> deductions = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (CustomerOrderCreateRequest.Item line : lines) {
            Dish dish = dishes.get(line.dishId());
            DishSku sku = resolveSku(dish, skusByDish.getOrDefault(dish.getId(), List.of()), line.skuId());
            BigDecimal price = sku == null ? dish.getPrice() : DishPricing.salePrice(dish, sku);
            BigDecimal amount = price.multiply(BigDecimal.valueOf(line.quantity())).setScale(2, RoundingMode.HALF_UP);
            total = total.add(amount);

            OrderItem item = new OrderItem();
            item.setStoreId(storeId);
            item.setOrderId(orderId);
            item.setOrderNo(orderNo);
            item.setDishId(dish.getId());
            item.setDishName(dish.getDishName());
            item.setSkuId(sku == null ? 0L : sku.getId());
            item.setSkuName(sku == null ? "" : sku.getSkuName());
            item.setPrice(price);
            item.setQuantity(line.quantity());
            item.setAmount(amount);
            item.setRemark(line.remark() == null ? "" : line.remark().trim());
            item.setStatus(itemStatus);
            items.add(item);

            if (sku != null) {
                deductions.add(new StockPreDeductService.Deduction(sku.getId(), line.quantity(),
                        sku.getStock() == null ? 0 : sku.getStock(),
                        dish.getDishName() + "/" + sku.getSkuName()));
            }
        }

        List<StockPreDeductService.Deduction> merged = StockPreDeductService.merge(deductions);
        stockPreDeductService.preDeduct(storeId, merged);
        registerRestoreOnRollback(storeId, merged);
        for (StockPreDeductService.Deduction deduction : merged) {
            deductStockInDb(storeId, deduction);
        }
        for (OrderItem item : items) {
            itemMapper.insert(item);
        }
        if (!merged.isEmpty()) {
            evictor.onStockChanged(storeId);
        }
        return total;
    }

    /**
     * 单规格加量：只扣库存、不插明细（或单改明细数量时用）。
     *
     * <p>与 {@link #appendItems} 共用同一套预扣 → 回滚注册 → 条件扣减；
     * 规格不可售按 4001「菜品不存在」，库存不足按 4003。
     */
    public void deductStockForSku(Long storeId, Long skuId, int quantity, String label) {
        if (skuId == null || skuId == 0L || quantity <= 0) {
            return;
        }
        DishSku sku = skuMapper.selectById(skuId);
        if (sku == null || !storeId.equals(sku.getStoreId()) || !Integer.valueOf(1).equals(sku.getStatus())) {
            throw new BizException(ErrorCode.PARAM_ERROR, "菜品不存在");
        }
        List<StockPreDeductService.Deduction> lines = List.of(new StockPreDeductService.Deduction(
                skuId, quantity, sku.getStock() == null ? 0 : sku.getStock(), label));
        stockPreDeductService.preDeduct(storeId, lines);
        registerRestoreOnRollback(storeId, lines);
        deductStockInDb(storeId, lines.get(0));
        evictor.onStockChanged(storeId);
    }

    /**
     * 退菜 / 减量回补一行库存：DB 条件加回 + Redis INCRBY，两侧失败都只 warn。
     *
     * <p>回补失败不能让退货失败：DB 回补失败只记 warn（库存少计，偏保守，不会超卖）；
     * Redis 回补失败由 {@link StockPreDeductService#restore} 自行 warn。
     */
    public void releaseStock(Long storeId, Long skuId, int quantity, String label) {
        if (skuId == null || skuId == 0L || quantity <= 0) {
            return;
        }
        try {
            int rows = skuMapper.addStock(storeId, skuId, quantity);
            if (rows == 0) {
                log.warn("库存回补未命中 skuId={} storeId={} 数量={} 标签={}", skuId, storeId, quantity, label);
            }
        } catch (Exception e) {
            log.warn("库存回补 DB 失败 storeId={} skuId={} 数量={} err={}", storeId, skuId, quantity, e.toString());
        }
        stockPreDeductService.restore(storeId, List.of(
                new StockPreDeductService.Deduction(skuId, quantity, 0, label)));
        evictor.onStockChanged(storeId);
    }
}
