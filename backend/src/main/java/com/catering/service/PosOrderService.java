package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.catering.common.BizException;
import com.catering.common.DiningTableStatus;
import com.catering.common.ErrorCode;
import com.catering.common.OrderItemStatus;
import com.catering.common.OrderStatus;
import com.catering.common.PaymentMethod;
import com.catering.common.PaymentStatus;
import com.catering.dto.CustomerCategoryVO;
import com.catering.dto.CustomerDishVO;
import com.catering.dto.CustomerOrderCreateRequest;
import com.catering.dto.CustomerOrderVO;
import com.catering.dto.PosAddItemsRequest;
import com.catering.dto.PosCheckoutRequest;
import com.catering.dto.PosMenuVO;
import com.catering.dto.PosOpenOrderRequest;
import com.catering.dto.PosOrderDetailVO;
import com.catering.dto.PosOrderItemVO;
import com.catering.dto.PosPaymentVO;
import com.catering.dto.PaymentCallbackVO;
import com.catering.dto.PosQuantityRequest;
import com.catering.dto.PosRemarkRequest;
import com.catering.dto.PosSettleRequest;
import com.catering.dto.PosSettleVO;
import com.catering.dto.PosTableOrdersVO;
import com.catering.entity.BizOrder;
import com.catering.entity.DiningTable;
import com.catering.entity.Dish;
import com.catering.entity.DishSku;
import com.catering.entity.Member;
import com.catering.entity.OrderItem;
import com.catering.entity.PaymentRecord;
import com.catering.mapper.BizOrderMapper;
import com.catering.mapper.DiningTableMapper;
import com.catering.mapper.DishMapper;
import com.catering.mapper.DishSkuMapper;
import com.catering.mapper.OrderItemMapper;
import com.catering.mapper.PaymentRecordMapper;
import com.catering.security.LoginUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

/**
 * POS 开单、改单、结账与结算（I-12，任务书 P-04/P-05/P-06、4.1、4.5、7.3）。
 *
 * <h3>锁顺序（固定，避免与结账形成环）</h3>
 * 发起结账与结算：<b>先锁桌台行（SELECT ... FOR UPDATE）→ 再锁订单行</b>；
 * 改单（加菜/改量/退菜/改备注）只锁订单行，<b>任何路径都不锁桌台行</b>。
 * 与 I-11 的清台（锁桌台 → 查订单）同序，与 I-06 的「先写订单、最后 UPDATE 桌台」也不成环。
 *
 * <h3>状态边界</h3>
 * 改单只允许订单 0/1；2 已出餐只能结算；收银端不改订单状态（不接单、不出餐）。
 * 桌台严格 2→3（发起结账）→4（末单支付成功），一律条件更新，影响 0 行即拒绝。
 *
 * <h3>优惠</h3>
 * 三类优惠的权限与计算顺序见 {@link PosDiscountPolicy}：先剔除赠送行，再对剩余金额打折，
 * 最后抹零；折扣总额受角色上限约束，赠送不能绕过上限。
 *
 * <h3>支付</h3>
 * 现金/银行卡即时落 status=1 的支付记录；微信/支付宝只生成 status=0 的<b>模拟支付单</b>
 * （内容 {@code MOCKPAY:<payNo>}，不是真实链接），由演示入口或轮询确认后置 1。
 * 会员储值（I-24，method=5）在同一事务内扣减会员余额后即时落 status=1，不走模拟支付单与回调（仅整单，不支持组合支付）。
 * 对账只统计 status=1；status=2 的关闭记录保留追溯。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PosOrderService {

    static final String ACTION_MODIFY = "改单";
    static final String ACTION_RETURN = "退菜";
    static final String ACTION_CHECKOUT = "发起结账";
    static final String ACTION_SETTLE = "结算";
    static final String ACTION_PAY_SUCCESS = "支付成功";
    static final String ACTION_MOCK_PAY = "模拟支付成功";
    static final String ACTION_CALLBACK_MOCK = "模拟支付回调";

    /** 模拟支付单标识前缀：只做展示，不含任何真实支付链接。 */
    static final String MOCK_PREFIX = "MOCKPAY:";

    private final BizOrderMapper orderMapper;
    private final OrderItemMapper itemMapper;
    private final DiningTableMapper tableMapper;
    private final DishMapper dishMapper;
    private final DishSkuMapper skuMapper;
    private final PaymentRecordMapper paymentMapper;
    private final CustomerOrderService customerOrderService;
    private final OrderService orderService;
    private final CustomerDishService customerDishService;
    private final OperationLogService operationLog;
    private final PushService pushService;
    private final PaymentCallbackSigner callbackSigner;
    private final PosMemberService posMemberService;

    // ------------------------------------------------------------------ 查询

    /** 本店可售菜单：复用顾客端可见性/定价，规格一次性批量补齐（无 N+1）。 */
    public PosMenuVO menu(LoginUser user) {
        Long storeId = requireStore(user);
        List<CustomerCategoryVO> categories = customerDishService.categories(storeId);
        List<CustomerDishVO> dishes = customerDishService.dishes(storeId, 0L);
        if (dishes.isEmpty()) {
            return new PosMenuVO(categories, List.of());
        }
        List<Long> dishIds = dishes.stream().map(CustomerDishVO::id).toList();
        Map<Long, Dish> dishMap = dishMapper.selectBatchIds(dishIds).stream()
                .collect(Collectors.toMap(Dish::getId, dish -> dish, (a, b) -> a));
        Map<Long, List<DishSku>> skuMap = skuMapper.selectList(new LambdaQueryWrapper<DishSku>()
                        .in(DishSku::getDishId, dishIds)
                        .eq(DishSku::getStatus, 1)
                        .orderByAsc(DishSku::getSortNo)
                        .orderByAsc(DishSku::getId))
                .stream()
                .collect(Collectors.groupingBy(DishSku::getDishId, LinkedHashMap::new, Collectors.toList()));

        List<PosMenuVO.Dish> rows = new ArrayList<>(dishes.size());
        for (CustomerDishVO dish : dishes) {
            Dish entity = dishMap.get(dish.id());
            List<PosMenuVO.Sku> skus = skuMap.getOrDefault(dish.id(), List.of()).stream()
                    .map(sku -> new PosMenuVO.Sku(sku.getId(), sku.getSkuName(),
                            entity == null ? sku.getPriceExtra() : DishPricing.salePrice(entity, sku),
                            DishPricing.isSkuSoldOut(sku)))
                    .toList();
            rows.add(new PosMenuVO.Dish(dish.id(), dish.dishName(), dish.unit(), dish.minPrice(),
                    dish.priceFrom(), dish.categoryId(), dish.categoryName(), dish.soldOut(), skus));
        }
        return new PosMenuVO(categories, rows);
    }

    /** 桌台当前未结账订单聚合（发起结账页与改单入口用）。 */
    public PosTableOrdersVO tableOrders(LoginUser user, Long tableId) {
        Long storeId = requireStore(user);
        DiningTable table = requireTable(storeId, tableId);
        return aggregate(storeId, table);
    }

    /** 订单详情（改单页与结算页共用）。 */
    public PosOrderDetailVO detail(LoginUser user, Long orderId) {
        Long storeId = requireStore(user);
        return toDetail(requireOrder(storeId, orderId));
    }

    /**
     * 按订单号查详情（I-14 退款入口）：扫码枪直接输入订单号定位，只读。
     * 只在本店范围内查找，他店订单号一律 404（不泄露其他门店是否存在）。
     */
    public PosOrderDetailVO detailByOrderNo(LoginUser user, String orderNo) {
        Long storeId = requireStore(user);
        if (orderNo == null || orderNo.isBlank()) {
            throw new BizException(ErrorCode.PARAM_ERROR, "订单号不能为空");
        }
        BizOrder order = orderMapper.selectOne(new LambdaQueryWrapper<BizOrder>()
                .eq(BizOrder::getStoreId, storeId)
                .eq(BizOrder::getOrderNo, orderNo.trim()));
        if (order == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        return toDetail(order);
    }

    // ------------------------------------------------------------------ 开单

    /**
     * 前台开单：桌台必须 1 已开台或 2 已下单（空闲 0 请先开台，不能借开单绕过开台）。
     * 复用 {@link CustomerOrderService#createPos}：幂等、桌台锁、撞单号重试、预扣与条件扣减全部同一套。
     */
    @Transactional
    public PosOrderDetailVO open(LoginUser user, PosOpenOrderRequest request) {
        Long storeId = requireStore(user);
        DiningTable table = requireTable(storeId, request.tableId());
        if (!isTableStatus(table, DiningTableStatus.OPENED)
                && !isTableStatus(table, DiningTableStatus.ORDERED)) {
            String suffix = isTableStatus(table, DiningTableStatus.IDLE) ? "（请先开台）" : "";
            throw new BizException(ErrorCode.TABLE_UNAVAILABLE,
                    "桌台当前为「" + tableStatusLabel(table.getStatus()) + "」，不允许开单" + suffix);
        }
        CustomerOrderCreateRequest create = new CustomerOrderCreateRequest(
                request.idempotentKey(), request.items(), request.remark());
        CustomerOrderVO created = customerOrderService.createPos(user, request.tableId(), create);
        BizOrder order = orderMapper.selectOne(new LambdaQueryWrapper<BizOrder>()
                .eq(BizOrder::getOrderNo, created.orderNo()));
        if (order == null) {
            throw new BizException(ErrorCode.ERROR, "开单成功但订单读取失败，请刷新后重试");
        }
        return toDetail(order);
    }

    // ------------------------------------------------------------------ 改单

    /** 加菜：订单 0/1 可改；新明细继承订单当前明细状态，金额与库存服务端重算。 */
    @Transactional
    public PosOrderDetailVO addItems(LoginUser user, Long orderId, PosAddItemsRequest request) {
        Long storeId = requireStore(user);
        BizOrder order = lockOrder(storeId, orderId);
        requireModifiable(order, ACTION_MODIFY);
        int itemStatus = order.getStatus() == OrderStatus.PENDING.getCode()
                ? OrderItem.STATUS_PENDING : OrderItem.STATUS_COOKING;
        BigDecimal added = orderService.appendItems(storeId, order.getId(), order.getOrderNo(),
                request.items(), itemStatus);
        return afterModify(user, order, ACTION_MODIFY,
                "加菜 " + request.items().size() + " 行，新增合计 " + money(added));
    }

    /** 改数量：传目标数量；增加扣库存，减少回补库存，金额随数量重算。 */
    @Transactional
    public PosOrderDetailVO changeQuantity(LoginUser user, Long orderId, Long itemId,
                                           PosQuantityRequest request) {
        Long storeId = requireStore(user);
        BizOrder order = lockOrder(storeId, orderId);
        requireModifiable(order, ACTION_MODIFY);
        OrderItem item = requireItem(storeId, orderId, itemId);
        if (Integer.valueOf(OrderItem.STATUS_REFUNDED).equals(item.getStatus())) {
            throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED, "该明细当前为「已退」，不允许修改数量");
        }
        int target = request.quantity();
        int delta = target - item.getQuantity();
        if (delta == 0) {
            return toDetail(order);
        }
        String label = itemLabel(item);
        if (delta > 0) {
            orderService.deductStockForSku(storeId, item.getSkuId(), delta, label);
        } else {
            orderService.releaseStock(storeId, item.getSkuId(), -delta, label);
        }
        BigDecimal amount = item.getPrice().multiply(BigDecimal.valueOf(target)).setScale(2, RoundingMode.HALF_UP);
        int rows = itemMapper.update(null, new LambdaUpdateWrapper<OrderItem>()
                .eq(OrderItem::getId, itemId)
                .eq(OrderItem::getOrderId, orderId)
                .eq(OrderItem::getStoreId, storeId)
                .ne(OrderItem::getStatus, OrderItem.STATUS_REFUNDED)
                .set(OrderItem::getQuantity, target)
                .set(OrderItem::getAmount, amount));
        if (rows == 0) {
            throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED, "该明细当前为「已退」，不允许修改数量");
        }
        return afterModify(user, order, ACTION_MODIFY,
                "改数量 " + label + " " + item.getQuantity() + "→" + target);
    }

    /** 退菜：明细置 3 并保留快照，按整行回补库存；不允许把订单退成空单。 */
    @Transactional
    public PosOrderDetailVO returnItem(LoginUser user, Long orderId, Long itemId) {
        Long storeId = requireStore(user);
        BizOrder order = lockOrder(storeId, orderId);
        requireModifiable(order, ACTION_RETURN);
        OrderItem item = requireItem(storeId, orderId, itemId);
        if (Integer.valueOf(OrderItem.STATUS_REFUNDED).equals(item.getStatus())) {
            throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED, "该明细当前为「已退」，不允许重复退菜");
        }
        long active = itemMapper.selectCount(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, orderId)
                .ne(OrderItem::getStatus, OrderItem.STATUS_REFUNDED));
        if (active <= 1) {
            throw new BizException(ErrorCode.PARAM_ERROR, "订单至少要保留一条有效明细，不能把订单退成空单");
        }
        int rows = itemMapper.update(null, new LambdaUpdateWrapper<OrderItem>()
                .eq(OrderItem::getId, itemId)
                .eq(OrderItem::getOrderId, orderId)
                .eq(OrderItem::getStoreId, storeId)
                .ne(OrderItem::getStatus, OrderItem.STATUS_REFUNDED)
                .set(OrderItem::getStatus, OrderItem.STATUS_REFUNDED));
        if (rows == 0) {
            throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED, "该明细当前为「已退」，不允许重复退菜");
        }
        orderService.releaseStock(storeId, item.getSkuId(), item.getQuantity(), itemLabel(item));
        return afterModify(user, order, ACTION_RETURN,
                "退菜 " + itemLabel(item) + " ×" + item.getQuantity() + "，回补库存");
    }

    /** 改整单备注：不改状态、不改金额，提交后推同状态 ORDER_STATUS 让 KDS 重拉。 */
    @Transactional
    public PosOrderDetailVO updateRemark(LoginUser user, Long orderId, PosRemarkRequest request) {
        Long storeId = requireStore(user);
        BizOrder order = lockOrder(storeId, orderId);
        requireModifiable(order, ACTION_MODIFY);
        String remark = request.remark() == null ? "" : request.remark().trim();
        int rows = orderMapper.update(null, new LambdaUpdateWrapper<BizOrder>()
                .eq(BizOrder::getId, orderId)
                .eq(BizOrder::getStoreId, storeId)
                .in(BizOrder::getStatus, OrderStatus.PENDING.getCode(), OrderStatus.COOKING.getCode())
                .set(BizOrder::getRemark, remark));
        if (rows == 0) {
            throw orderNotAllowed(reloadOrder(orderId), ACTION_MODIFY);
        }
        operationLog.record(user, ACTION_MODIFY, OperationLogService.OBJECT_ORDER, orderId,
                "订单 " + order.getOrderNo() + " 改备注：" + (remark.isEmpty() ? "（清空）" : remark));
        pushService.pushOrderStatusAfterCommit(storeId, order.getOrderNo(), order.getStatus(), order.getStatus());
        return toDetail(reloadOrder(orderId));
    }

    // ------------------------------------------------------------------ 结账

    /**
     * 发起结账：桌台 2→3，前置为该桌存在未结账订单且全部已出餐（2）。
     * 先锁桌台行，再查订单；不把 EXISTS 子查询塞进 UPDATE。
     */
    @Transactional
    public PosTableOrdersVO checkout(LoginUser user, PosCheckoutRequest request) {
        Long storeId = requireStore(user);
        DiningTable table = lockTable(storeId, request.tableId());
        if (table == null) {
            throw tableMissing(request.tableId(), storeId);
        }
        if (!isTableStatus(table, DiningTableStatus.ORDERED)) {
            throw tableUnavailable(table, ACTION_CHECKOUT);
        }
        List<BizOrder> unpaid = unpaidOrders(storeId, table.getId());
        if (unpaid.isEmpty()) {
            throw new BizException(ErrorCode.TABLE_UNAVAILABLE, "该桌没有未结账订单，不允许发起结账");
        }
        long notReady = unpaid.stream()
                .filter(order -> !Integer.valueOf(OrderStatus.READY.getCode()).equals(order.getStatus()))
                .count();
        if (notReady > 0) {
            throw new BizException(ErrorCode.TABLE_UNAVAILABLE,
                    "桌台当前为「" + statusOf(table.getStatus()).getLabel() + "」，仍有 "
                            + notReady + " 张订单未出餐，不允许发起结账");
        }
        int rows = tableMapper.update(null, new LambdaUpdateWrapper<DiningTable>()
                .eq(DiningTable::getId, table.getId())
                .eq(DiningTable::getStoreId, storeId)
                .eq(DiningTable::getStatus, DiningTableStatus.ORDERED.getCode())
                .set(DiningTable::getStatus, DiningTableStatus.PENDING_PAYMENT.getCode()));
        if (rows == 0) {
            throw tableChanged(table.getId(), storeId, ACTION_CHECKOUT);
        }
        table.setStatus(DiningTableStatus.PENDING_PAYMENT.getCode());
        BigDecimal total = unpaid.stream().map(order -> money(order.getPayAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        operationLog.record(user, ACTION_CHECKOUT, OperationLogService.OBJECT_TABLE, table.getId(),
                "桌台 " + table.getTableNo() + " 2→3，订单 " + unpaid.size() + " 张，应收合计 " + money(total));
        pushService.pushTableStatusAfterCommit(storeId, table.getId(), DiningTableStatus.PENDING_PAYMENT.getCode());
        return aggregate(storeId, table);
    }

    /**
     * 结算时自动补「发起结账」：桌台 2→3（调用方已持有桌台行锁且在结算事务内）。
     *
     * <p>与 {@link #checkout} 同一套前置条件：该桌存在未结账订单且全部已出餐。
     * 未全部出餐抛 4002「仍有 N 张订单未出餐，不允许结算」，桌台与订单都不改动。
     */
    private void autoCheckoutWithinSettle(LoginUser user, Long storeId, DiningTable table) {
        List<BizOrder> unpaid = unpaidOrders(storeId, table.getId());
        if (unpaid.isEmpty()) {
            throw new BizException(ErrorCode.TABLE_UNAVAILABLE, "该桌没有未结账订单，不允许结算");
        }
        long notReady = unpaid.stream()
                .filter(order -> !Integer.valueOf(OrderStatus.READY.getCode()).equals(order.getStatus()))
                .count();
        if (notReady > 0) {
            throw new BizException(ErrorCode.TABLE_UNAVAILABLE,
                    "桌台当前为「" + statusOf(table.getStatus()).getLabel() + "」，仍有 "
                            + notReady + " 张订单未出餐，不允许结算");
        }
        int rows = tableMapper.update(null, new LambdaUpdateWrapper<DiningTable>()
                .eq(DiningTable::getId, table.getId())
                .eq(DiningTable::getStoreId, storeId)
                .eq(DiningTable::getStatus, DiningTableStatus.ORDERED.getCode())
                .set(DiningTable::getStatus, DiningTableStatus.PENDING_PAYMENT.getCode()));
        if (rows == 0) {
            throw tableChanged(table.getId(), storeId, ACTION_SETTLE);
        }
        table.setStatus(DiningTableStatus.PENDING_PAYMENT.getCode());
        BigDecimal total = unpaid.stream().map(order -> money(order.getPayAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        operationLog.record(user, ACTION_CHECKOUT, OperationLogService.OBJECT_TABLE, table.getId(),
                "桌台 " + table.getTableNo() + " 2→3（结算时自动发起结账），订单 " + unpaid.size()
                        + " 张，应收合计 " + money(total));
        pushService.pushTableStatusAfterCommit(storeId, table.getId(), DiningTableStatus.PENDING_PAYMENT.getCode());
    }

    // ------------------------------------------------------------------ 结算

    /**
     * 结算：订单必须 2（否则 4004）；桌台允许 2 已下单或 3 待结账，其他状态 4002。
     *
     * <p>桌台仍为 2（已下单）时，在<b>同一事务、同一把桌台行锁</b>内自动补做「发起结账」
     * （校验该桌所有未结账订单都已出餐 → 桌台 2→3 → 记「发起结账」日志 → 推 TABLE_STATUS(3)），
     * 之后继续原有结算；未全部出餐时 4002 并提示「仍有 N 张订单未出餐，不允许结算」。
     * 若后续结算失败（折扣超限等），整个事务回滚，不会留下「已发起结账但未结算」的半状态。
     *
     * <p>现金/银行卡/会员储值（I-24）即时完成；微信/支付宝只生成待支付的模拟支付单，订单保持 2，等演示触发或轮询确认。
     *
     * <p>会员储值（method=5）：{@code memberId} 必填（缺 4001「请选择会员」）；同一事务内先条件扣减会员余额
     * （余额不足 4001「会员余额不足」，会员不存在/停用/他店 4001「会员不存在或已停用」），再写 payment_record（method=5、PAID）
     * 与 PAY 流水；任何步骤失败整笔事务回滚，不留脏数据。method≠5 时忽略 memberId。
     */
    @Transactional
    public PosSettleVO settle(LoginUser user, Long orderId, PosSettleRequest request) {
        Long storeId = requireStore(user);
        PaymentMethod method = PaymentMethod.of(request.method());
        if (method == null) {
            throw new BizException(ErrorCode.PARAM_ERROR,
                    "支付方式只能是 1 微信 / 2 支付宝 / 3 现金 / 4 银行卡 / 5 会员储值");
        }
        boolean memberBalance = method == PaymentMethod.MEMBER_BALANCE;
        if (memberBalance && request.memberId() == null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "请选择会员");
        }
        BizOrder snapshot = orderMapper.selectById(orderId);
        if (snapshot == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        if (!storeId.equals(snapshot.getStoreId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权操作其他门店的订单");
        }
        // 锁顺序：桌台 → 订单
        DiningTable table = lockTable(storeId, snapshot.getTableId());
        if (table == null) {
            throw tableMissing(snapshot.getTableId(), storeId);
        }
        BizOrder order = lockOrder(storeId, orderId);
        // 终态/异常订单（已结账、已取消、已退款等）先按既有口径 4004，不因桌台状态改变提示
        int currentStatus = order.getStatus() == null ? -1 : order.getStatus();
        if (currentStatus != OrderStatus.PENDING.getCode()
                && currentStatus != OrderStatus.COOKING.getCode()
                && currentStatus != OrderStatus.READY.getCode()) {
            throw orderNotAllowed(order, ACTION_SETTLE);
        }
        if (isTableStatus(table, DiningTableStatus.ORDERED)) {
            autoCheckoutWithinSettle(user, storeId, table);
        } else if (!isTableStatus(table, DiningTableStatus.PENDING_PAYMENT)) {
            throw new BizException(ErrorCode.TABLE_UNAVAILABLE,
                    "桌台当前为「" + statusOf(table.getStatus()).getLabel() + "」，不允许结算");
        }
        if (!Integer.valueOf(OrderStatus.READY.getCode()).equals(order.getStatus())) {
            throw orderNotAllowed(order, ACTION_SETTLE);
        }

        Breakdown breakdown = computeDiscount(user, activeItems(orderId), request);
        // 会员储值：先条件扣减余额并写 PAY 流水（失败 4001 会让整个事务回滚，订单/桌台/支付单均不变）
        Member paidMember = memberBalance
                ? posMemberService.pay(user, storeId, request.memberId(), breakdown.pay(), order)
                : null;
        boolean immediate = method.isImmediate();
        LocalDateTime now = LocalDateTime.now();

        LambdaUpdateWrapper<BizOrder> update = new LambdaUpdateWrapper<BizOrder>()
                .eq(BizOrder::getId, orderId)
                .eq(BizOrder::getStoreId, storeId)
                .eq(BizOrder::getStatus, OrderStatus.READY.getCode())
                .set(BizOrder::getTotalAmount, breakdown.total())
                .set(BizOrder::getDiscountAmount, breakdown.discount())
                .set(BizOrder::getPayAmount, breakdown.pay());
        if (immediate) {
            update.set(BizOrder::getStatus, OrderStatus.SETTLED.getCode()).setSql("settled_at = NOW()");
        }
        if (orderMapper.update(null, update) == 0) {
            throw orderNotAllowed(reloadOrder(orderId), ACTION_SETTLE);
        }

        // 同一订单旧的待支付模拟单统一关闭（保留追溯，不删除）
        paymentMapper.update(null, new LambdaUpdateWrapper<PaymentRecord>()
                .eq(PaymentRecord::getOrderId, orderId)
                .eq(PaymentRecord::getStoreId, storeId)
                .eq(PaymentRecord::getStatus, PaymentStatus.PENDING.getCode())
                .set(PaymentRecord::getStatus, PaymentStatus.CLOSED.getCode()));

        PaymentRecord payment = new PaymentRecord();
        payment.setPayNo(nextPayNo());
        payment.setStoreId(storeId);
        payment.setOrderId(orderId);
        payment.setOrderNo(order.getOrderNo());
        payment.setMethod(method.getCode());
        payment.setAmount(breakdown.pay());
        payment.setStatus(immediate ? PaymentStatus.PAID.getCode() : PaymentStatus.PENDING.getCode());
        payment.setOperatorId(user.getUserId() == null ? 0L : user.getUserId());
        payment.setPaidAt(immediate ? now : null);
        payment.setCreatedAt(now);
        payment.setUpdatedAt(now);
        insertPayment(payment);

        Integer tableStatus = table.getStatus();
        if (immediate) {
            tableStatus = markTablePendingClean(storeId, table.getId());
            pushService.pushOrderStatusAfterCommit(storeId, order.getOrderNo(),
                    OrderStatus.READY.getCode(), OrderStatus.SETTLED.getCode());
        }
        operationLog.record(user, immediate ? ACTION_PAY_SUCCESS : ACTION_SETTLE,
                OperationLogService.OBJECT_ORDER, orderId,
                "订单 " + order.getOrderNo() + " 方式=" + method.getLabel()
                        + " 方式类型=" + (immediate ? "即时" : "模拟支付")
                        + " 应收=" + breakdown.pay() + " 优惠=" + breakdown.discount()
                        + " 赠送=" + breakdown.giftAmount() + " 支付单=" + payment.getPayNo()
                        + (paidMember == null ? ""
                        : " 会员=" + paidMember.getName() + "/" + paidMember.getPhone()
                        + " 余额=" + paidMember.getBalance()));
        log.info("POS 结算 storeId={} orderNo={} method={} immediate={} pay={} discount={}",
                storeId, order.getOrderNo(), method.getCode(), immediate, breakdown.pay(), breakdown.discount());
        return new PosSettleVO(toDetail(reloadOrder(orderId)), toPaymentVO(payment),
                tableStatus, tableStatusLabel(tableStatus));
    }

    /** 支付单状态（前端轮询用）。只读，不改变任何状态。 */
    public PosPaymentVO payment(LoginUser user, String payNo) {
        Long storeId = requireStore(user);
        return toPaymentVO(requirePayment(storeId, payNo));
    }

    /**
     * 演示：触发模拟支付成功（UI 必须标注「模拟」）。
     *
     * <p>幂等与残留处理：
     * <ul>
     *   <li>订单已是 3（例如已现金结算）：把仍是 0 的旧支付单关闭并返回 200，不重复改单、不新增已支付记录；</li>
     *   <li>支付单已是 1：直接返回 200；</li>
     *   <li>支付单已被关闭而订单仍未结：4004，不允许复活旧单。</li>
     * </ul>
     */
    @Transactional
    public PosPaymentVO mockSuccess(LoginUser user, String payNo) {
        Long storeId = requireStore(user);
        PaymentRecord payment = requirePayment(storeId, payNo);
        BizOrder order = orderMapper.selectById(payment.getOrderId());
        if (order == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        if (Integer.valueOf(OrderStatus.SETTLED.getCode()).equals(order.getStatus())) {
            if (Integer.valueOf(PaymentStatus.PENDING.getCode()).equals(payment.getStatus())) {
                int closed = paymentMapper.update(null, new LambdaUpdateWrapper<PaymentRecord>()
                        .eq(PaymentRecord::getId, payment.getId())
                        .eq(PaymentRecord::getStatus, PaymentStatus.PENDING.getCode())
                        .set(PaymentRecord::getStatus, PaymentStatus.CLOSED.getCode()));
                if (closed > 0) {
                    log.info("模拟支付单因订单已结算而关闭 payNo={} orderNo={}", payNo, order.getOrderNo());
                }
            }
            return toPaymentVO(requirePayment(storeId, payNo));
        }
        if (Integer.valueOf(PaymentStatus.PAID.getCode()).equals(payment.getStatus())) {
            return toPaymentVO(payment);
        }
        if (Integer.valueOf(PaymentStatus.CLOSED.getCode()).equals(payment.getStatus())) {
            throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                    "支付单当前为「" + PaymentStatus.labelOf(payment.getStatus()) + "」，不允许支付");
        }
        if (!Integer.valueOf(OrderStatus.READY.getCode()).equals(order.getStatus())) {
            throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                    "订单当前为「" + OrderStatus.labelOf(order.getStatus()) + "」，不允许支付");
        }
        DiningTable table = lockTable(storeId, order.getTableId());
        if (table == null) {
            throw tableMissing(order.getTableId(), storeId);
        }
        LocalDateTime now = LocalDateTime.now();
        int paid = paymentMapper.update(null, new LambdaUpdateWrapper<PaymentRecord>()
                .eq(PaymentRecord::getId, payment.getId())
                .eq(PaymentRecord::getStoreId, storeId)
                .eq(PaymentRecord::getStatus, PaymentStatus.PENDING.getCode())
                .set(PaymentRecord::getStatus, PaymentStatus.PAID.getCode())
                .set(PaymentRecord::getPaidAt, now));
        if (paid == 0) {
            // 并发下已被处理：不再改单，返回最新支付状态
            return toPaymentVO(requirePayment(storeId, payNo));
        }
        int rows = orderMapper.update(null, new LambdaUpdateWrapper<BizOrder>()
                .eq(BizOrder::getId, order.getId())
                .eq(BizOrder::getStoreId, storeId)
                .eq(BizOrder::getStatus, OrderStatus.READY.getCode())
                .set(BizOrder::getStatus, OrderStatus.SETTLED.getCode())
                .setSql("settled_at = NOW()"));
        if (rows == 0) {
            throw orderNotAllowed(reloadOrder(order.getId()), "支付");
        }
        markTablePendingClean(storeId, table.getId());
        operationLog.record(user, ACTION_MOCK_PAY, OperationLogService.OBJECT_ORDER, order.getId(),
                "订单 " + order.getOrderNo() + " 模拟支付成功（演示入口，非真实支付） 支付单=" + payNo
                        + " 金额=" + payment.getAmount());
        pushService.pushOrderStatusAfterCommit(storeId, order.getOrderNo(),
                OrderStatus.READY.getCode(), OrderStatus.SETTLED.getCode());
        return toPaymentVO(requirePayment(storeId, payNo));
    }

    /**
     * 模拟支付回调（第三方支付通道语义，公开端点 + HMAC 签名）：验签 → 时间戳窗口 → 状态机 → 幂等。
     *
     * <p>与 {@link #mockSuccess} 的区别：没有员工令牌，支付单按 payNo 直接定位；
     * 已支付 / 订单已结账的重复回调一律返回 200 当前状态（幂等，不新增日志、不改单）；
     * 支付单已关闭或订单未出餐 4004；签名错误 403；时间戳超出窗口 4001。
     * 与 mockSuccess 复用同一套锁顺序（桌台行 → 条件更新支付单 → 条件更新订单）与状态规则。
     */
    @Transactional
    public PaymentCallbackVO mockCallback(String payNoRaw, Long timestamp, String sign) {
        if (payNoRaw == null || payNoRaw.isBlank()) {
            throw new BizException(ErrorCode.PARAM_ERROR, "payNo 不能为空");
        }
        if (timestamp == null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "timestamp 不能为空");
        }
        if (sign == null || sign.isBlank()) {
            throw new BizException(ErrorCode.PARAM_ERROR, "sign 不能为空");
        }
        String payNo = payNoRaw.trim();
        if (!callbackSigner.timestampFresh(timestamp)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "回调时间戳已过期");
        }
        if (!callbackSigner.verify(payNo, timestamp, sign)) {
            throw new BizException(ErrorCode.FORBIDDEN, "支付回调签名校验失败");
        }
        PaymentRecord payment = findPaymentByPayNo(payNo);
        if (payment == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "支付单不存在");
        }
        Long storeId = payment.getStoreId();
        BizOrder order = orderMapper.selectById(payment.getOrderId());
        if (order == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        if (Integer.valueOf(OrderStatus.SETTLED.getCode()).equals(order.getStatus())) {
            // 幂等：订单已结账（可能是其他方式先结或重复回调），仍待支付的旧单关闭，不重复改单
            if (Integer.valueOf(PaymentStatus.PENDING.getCode()).equals(payment.getStatus())) {
                paymentMapper.update(null, new LambdaUpdateWrapper<PaymentRecord>()
                        .eq(PaymentRecord::getId, payment.getId())
                        .eq(PaymentRecord::getStatus, PaymentStatus.PENDING.getCode())
                        .set(PaymentRecord::getStatus, PaymentStatus.CLOSED.getCode()));
            }
            return toCallbackVO(reloadPayment(payNo));
        }
        if (Integer.valueOf(PaymentStatus.PAID.getCode()).equals(payment.getStatus())) {
            return toCallbackVO(payment);
        }
        if (Integer.valueOf(PaymentStatus.CLOSED.getCode()).equals(payment.getStatus())) {
            throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                    "支付单当前为「" + PaymentStatus.labelOf(payment.getStatus()) + "」，不允许支付");
        }
        if (!Integer.valueOf(OrderStatus.READY.getCode()).equals(order.getStatus())) {
            throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                    "订单当前为「" + OrderStatus.labelOf(order.getStatus()) + "」，不允许支付");
        }
        DiningTable table = lockTable(storeId, order.getTableId());
        if (table == null) {
            throw tableMissing(order.getTableId(), storeId);
        }
        LocalDateTime now = LocalDateTime.now();
        int paid = paymentMapper.update(null, new LambdaUpdateWrapper<PaymentRecord>()
                .eq(PaymentRecord::getId, payment.getId())
                .eq(PaymentRecord::getStoreId, storeId)
                .eq(PaymentRecord::getStatus, PaymentStatus.PENDING.getCode())
                .set(PaymentRecord::getStatus, PaymentStatus.PAID.getCode())
                .set(PaymentRecord::getPaidAt, now));
        if (paid == 0) {
            // 并发下已被处理：不再改单，返回最新支付状态（幂等）
            return toCallbackVO(reloadPayment(payNo));
        }
        int rows = orderMapper.update(null, new LambdaUpdateWrapper<BizOrder>()
                .eq(BizOrder::getId, order.getId())
                .eq(BizOrder::getStoreId, storeId)
                .eq(BizOrder::getStatus, OrderStatus.READY.getCode())
                .set(BizOrder::getStatus, OrderStatus.SETTLED.getCode())
                .setSql("settled_at = NOW()"));
        if (rows == 0) {
            throw orderNotAllowed(reloadOrder(order.getId()), "支付");
        }
        markTablePendingClean(storeId, table.getId());
        operationLog.recordSystem(storeId, "支付回调（模拟）", ACTION_CALLBACK_MOCK,
                OperationLogService.OBJECT_ORDER, order.getId(),
                "订单 " + order.getOrderNo() + " 模拟支付回调成功 支付单=" + payNo
                        + " 金额=" + payment.getAmount());
        log.info("POS 模拟支付回调 storeId={} orderNo={} payNo={} amount={}",
                storeId, order.getOrderNo(), payNo, payment.getAmount());
        pushService.pushOrderStatusAfterCommit(storeId, order.getOrderNo(),
                OrderStatus.READY.getCode(), OrderStatus.SETTLED.getCode());
        return toCallbackVO(reloadPayment(payNo));
    }

    // ------------------------------------------------------------------ 优惠计算

    /**
     * 优惠计算与上限校验（顺序见类注释）：
     * 1) 剔除赠送行；2) 对剩余金额打折；3) 抹零；4) discount = total - pay。
     * 任一角色上限被突破 → 403；应付 ≤ 0 → 4001（不允许 0 元支付记录）。
     */
    private Breakdown computeDiscount(LoginUser user, List<OrderItem> items, PosSettleRequest request) {
        BigDecimal total = items.stream().map(item -> money(item.getAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.signum() <= 0) {
            throw new BizException(ErrorCode.PARAM_ERROR, "订单金额为 0，不能结算");
        }
        List<Long> giftIds = request.giftItemIds() == null ? List.of()
                : request.giftItemIds().stream().filter(Objects::nonNull).distinct().toList();
        BigDecimal giftAmount = BigDecimal.ZERO;
        if (!giftIds.isEmpty()) {
            if (!PosDiscountPolicy.giftAllowed(user)) {
                throw new BizException(ErrorCode.FORBIDDEN, "当前角色不允许单品赠送（仅店长及以上）");
            }
            Map<Long, OrderItem> byId = items.stream()
                    .collect(Collectors.toMap(OrderItem::getId, item -> item, (a, b) -> a));
            for (Long giftId : giftIds) {
                OrderItem gift = byId.get(giftId);
                if (gift == null) {
                    throw new BizException(ErrorCode.PARAM_ERROR, "赠送明细不存在或已退");
                }
                giftAmount = giftAmount.add(money(gift.getAmount()));
            }
        }
        BigDecimal rate = request.discountRate() == null ? BigDecimal.ONE : request.discountRate();
        if (rate.compareTo(BigDecimal.ZERO) <= 0 || rate.compareTo(BigDecimal.ONE) > 0) {
            throw new BizException(ErrorCode.PARAM_ERROR, "折扣率必须在 (0,1] 之间，例如 0.95 表示 95 折");
        }
        BigDecimal base = total.subtract(giftAmount);
        BigDecimal rateDiscount = base.multiply(BigDecimal.ONE.subtract(rate)).setScale(2, RoundingMode.HALF_UP);
        BigDecimal pay = base.subtract(rateDiscount);
        if (Boolean.TRUE.equals(request.roundOff())) {
            BigDecimal rounded = pay.setScale(0, RoundingMode.DOWN);
            BigDecimal diff = pay.subtract(rounded);
            if (diff.compareTo(PosDiscountPolicy.maxRoundOff()) > 0) {
                throw new BizException(ErrorCode.PARAM_ERROR, "抹零差额不能超过 1.00 元");
            }
            pay = rounded;
        }
        pay = pay.setScale(2, RoundingMode.HALF_UP);
        if (pay.signum() <= 0) {
            throw new BizException(ErrorCode.PARAM_ERROR, "应收金额必须大于 0，不能结算");
        }
        BigDecimal discount = total.subtract(pay).setScale(2, RoundingMode.HALF_UP);
        BigDecimal limit = PosDiscountPolicy.limitOf(user);
        if (!PosDiscountPolicy.withinLimit(discount, total, limit)) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "折扣幅度超过当前角色上限（最多 " + PosDiscountPolicy.percentText(limit) + "）");
        }
        return new Breakdown(total, discount, pay, giftAmount, rateDiscount);
    }

    /** 一次优惠计算的中间结果；discount 已含赠送、折扣与抹零。 */
    private record Breakdown(BigDecimal total, BigDecimal discount, BigDecimal pay,
                             BigDecimal giftAmount, BigDecimal rateDiscount) {
    }

    // ------------------------------------------------------------------ 内部：改单后重算

    /** 改单后统一重算并推同状态 ORDER_STATUS；金额不信任前端。 */
    private PosOrderDetailVO afterModify(LoginUser user, BizOrder order, String action, String detail) {
        Long storeId = order.getStoreId();
        List<OrderItem> items = activeItems(order.getId());
        BigDecimal total = items.stream().map(item -> money(item.getAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        int rows = orderMapper.update(null, new LambdaUpdateWrapper<BizOrder>()
                .eq(BizOrder::getId, order.getId())
                .eq(BizOrder::getStoreId, storeId)
                .in(BizOrder::getStatus, OrderStatus.PENDING.getCode(), OrderStatus.COOKING.getCode())
                .set(BizOrder::getTotalAmount, total)
                .set(BizOrder::getDiscountAmount, BigDecimal.ZERO.setScale(2))
                .set(BizOrder::getPayAmount, total));
        if (rows == 0) {
            throw orderNotAllowed(reloadOrder(order.getId()), action);
        }
        operationLog.record(user, action, OperationLogService.OBJECT_ORDER, order.getId(),
                "订单 " + order.getOrderNo() + " " + detail + " 合计 " + money(total));
        pushService.pushOrderStatusAfterCommit(storeId, order.getOrderNo(), order.getStatus(), order.getStatus());
        return toDetail(reloadOrder(order.getId()));
    }

    /** 末单结算后把桌台 3→4；仍有未结账单则保持 3。返回最新桌台状态。 */
    private Integer markTablePendingClean(Long storeId, Long tableId) {
        long unpaid = orderMapper.selectCount(new LambdaQueryWrapper<BizOrder>()
                .eq(BizOrder::getStoreId, storeId)
                .eq(BizOrder::getTableId, tableId)
                .in(BizOrder::getStatus, OrderStatus.PENDING.getCode(),
                        OrderStatus.COOKING.getCode(), OrderStatus.READY.getCode()));
        if (unpaid > 0) {
            return DiningTableStatus.PENDING_PAYMENT.getCode();
        }
        int rows = tableMapper.update(null, new LambdaUpdateWrapper<DiningTable>()
                .eq(DiningTable::getId, tableId)
                .eq(DiningTable::getStoreId, storeId)
                .eq(DiningTable::getStatus, DiningTableStatus.PENDING_PAYMENT.getCode())
                .set(DiningTable::getStatus, DiningTableStatus.PENDING_CLEAN.getCode()));
        if (rows == 0) {
            DiningTable current = tableMapper.selectById(tableId);
            return current == null ? DiningTableStatus.PENDING_PAYMENT.getCode() : current.getStatus();
        }
        pushService.pushTableStatusAfterCommit(storeId, tableId, DiningTableStatus.PENDING_CLEAN.getCode());
        return DiningTableStatus.PENDING_CLEAN.getCode();
    }

    // ------------------------------------------------------------------ 内部：查询与校验

    private List<BizOrder> unpaidOrders(Long storeId, Long tableId) {
        return orderMapper.selectList(new LambdaQueryWrapper<BizOrder>()
                .eq(BizOrder::getStoreId, storeId)
                .eq(BizOrder::getTableId, tableId)
                .in(BizOrder::getStatus, OrderStatus.PENDING.getCode(),
                        OrderStatus.COOKING.getCode(), OrderStatus.READY.getCode())
                .orderByAsc(BizOrder::getCreatedAt)
                .orderByAsc(BizOrder::getId));
    }

    private List<OrderItem> activeItems(Long orderId) {
        return itemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, orderId)
                .ne(OrderItem::getStatus, OrderItem.STATUS_REFUNDED)
                .orderByAsc(OrderItem::getId));
    }

    private PosTableOrdersVO aggregate(Long storeId, DiningTable table) {
        List<BizOrder> orders = unpaidOrders(storeId, table.getId());
        Map<Long, Long> counts = new LinkedHashMap<>();
        if (!orders.isEmpty()) {
            List<Long> ids = orders.stream().map(BizOrder::getId).toList();
            itemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                            .select(OrderItem::getOrderId)
                            .in(OrderItem::getOrderId, ids)
                            .ne(OrderItem::getStatus, OrderItem.STATUS_REFUNDED))
                    .forEach(item -> counts.merge(item.getOrderId(), 1L, Long::sum));
        }
        List<PosTableOrdersVO.OrderBrief> briefs = orders.stream()
                .map(order -> new PosTableOrdersVO.OrderBrief(order.getId(), order.getOrderNo(),
                        order.getStatus(), OrderStatus.labelOf(order.getStatus()),
                        money(order.getTotalAmount()), money(order.getDiscountAmount()), money(order.getPayAmount()),
                        counts.getOrDefault(order.getId(), 0L).intValue(), order.getCreatedAt()))
                .toList();
        BigDecimal total = orders.stream().map(order -> money(order.getPayAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new PosTableOrdersVO(table.getId(), table.getTableNo(), table.getArea(),
                table.getStatus(), statusOf(table.getStatus()).getLabel(), money(total), briefs);
    }

    private PosOrderDetailVO toDetail(BizOrder order) {
        List<OrderItem> items = itemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, order.getId())
                .orderByAsc(OrderItem::getId));
        return new PosOrderDetailVO(order.getId(), order.getOrderNo(), order.getTableId(), order.getTableNo(),
                order.getSource(), order.getStatus(), OrderStatus.labelOf(order.getStatus()),
                money(order.getTotalAmount()), money(order.getDiscountAmount()), money(order.getPayAmount()),
                order.getRemark() == null ? "" : order.getRemark(), order.getCreatedAt(), order.getSettledAt(),
                items.stream().map(this::toItemVO).toList());
    }

    private PosOrderItemVO toItemVO(OrderItem item) {
        return new PosOrderItemVO(item.getId(), item.getDishId(), item.getSkuId(), item.getDishName(),
                item.getSkuName() == null ? "" : item.getSkuName(), money(item.getPrice()),
                item.getQuantity(), money(item.getAmount()),
                item.getRemark() == null ? "" : item.getRemark(), item.getStatus(),
                OrderItemStatus.labelOf(item.getStatus()));
    }

    private PosPaymentVO toPaymentVO(PaymentRecord payment) {
        boolean mock = !PaymentMethod.of(payment.getMethod()).isImmediate();
        return new PosPaymentVO(payment.getPayNo(), payment.getOrderId(), payment.getOrderNo(),
                payment.getMethod(), PaymentMethod.labelOf(payment.getMethod()), money(payment.getAmount()),
                payment.getStatus(), PaymentStatus.labelOf(payment.getStatus()), payment.getPaidAt(),
                mock ? MOCK_PREFIX + payment.getPayNo() : null);
    }

    private BizOrder requireOrder(Long storeId, Long orderId) {
        BizOrder order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        if (!storeId.equals(order.getStoreId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权操作其他门店的订单");
        }
        return order;
    }

    private BizOrder lockOrder(Long storeId, Long orderId) {
        BizOrder order = orderMapper.selectOne(new LambdaQueryWrapper<BizOrder>()
                .eq(BizOrder::getId, orderId)
                .eq(BizOrder::getStoreId, storeId)
                .last("FOR UPDATE"));
        if (order != null) {
            return order;
        }
        return requireOrder(storeId, orderId);
    }

    private DiningTable lockTable(Long storeId, Long tableId) {
        return tableMapper.selectOne(new LambdaQueryWrapper<DiningTable>()
                .eq(DiningTable::getId, tableId)
                .eq(DiningTable::getStoreId, storeId)
                .last("FOR UPDATE"));
    }

    private DiningTable requireTable(Long storeId, Long tableId) {
        DiningTable table = tableMapper.selectById(tableId);
        if (table == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "桌台不存在");
        }
        if (!storeId.equals(table.getStoreId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权操作其他门店的桌台");
        }
        return table;
    }

    private BizException tableMissing(Long tableId, Long storeId) {
        DiningTable existing = tableMapper.selectById(tableId);
        if (existing == null) {
            return new BizException(ErrorCode.NOT_FOUND, "桌台不存在");
        }
        if (!storeId.equals(existing.getStoreId())) {
            return new BizException(ErrorCode.FORBIDDEN, "无权操作其他门店的桌台");
        }
        return new BizException(ErrorCode.NOT_FOUND, "桌台不存在");
    }

    private BizException tableChanged(Long tableId, Long storeId, String action) {
        DiningTable current = tableMapper.selectById(tableId);
        if (current == null) {
            return new BizException(ErrorCode.NOT_FOUND, "桌台不存在");
        }
        if (!storeId.equals(current.getStoreId())) {
            return new BizException(ErrorCode.FORBIDDEN, "无权操作其他门店的桌台");
        }
        return tableUnavailable(current, action);
    }

    private BizException tableUnavailable(DiningTable table, String action) {
        return new BizException(ErrorCode.TABLE_UNAVAILABLE,
                "桌台当前为「" + statusOf(table.getStatus()).getLabel() + "」，不允许" + action);
    }

    private OrderItem requireItem(Long storeId, Long orderId, Long itemId) {
        OrderItem item = itemMapper.selectOne(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getId, itemId)
                .eq(OrderItem::getOrderId, orderId)
                .eq(OrderItem::getStoreId, storeId));
        if (item == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "订单明细不存在");
        }
        return item;
    }

    private PaymentRecord findPaymentByPayNo(String payNo) {
        return paymentMapper.selectOne(new LambdaQueryWrapper<PaymentRecord>()
                .eq(PaymentRecord::getPayNo, payNo.trim())
                .last("LIMIT 1"));
    }

    private PaymentRecord reloadPayment(String payNo) {
        PaymentRecord payment = findPaymentByPayNo(payNo);
        if (payment == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "支付单不存在");
        }
        return payment;
    }

    private PaymentCallbackVO toCallbackVO(PaymentRecord payment) {
        return new PaymentCallbackVO(payment.getPayNo(), payment.getOrderNo(), payment.getStatus(),
                PaymentStatus.labelOf(payment.getStatus()), payment.getPaidAt());
    }

    private PaymentRecord requirePayment(Long storeId, String payNo) {
        if (payNo == null || payNo.isBlank()) {
            throw new BizException(ErrorCode.PARAM_ERROR, "支付单号不能为空");
        }
        PaymentRecord payment = paymentMapper.selectOne(new LambdaQueryWrapper<PaymentRecord>()
                .eq(PaymentRecord::getPayNo, payNo.trim()));
        if (payment == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "支付单不存在");
        }
        if (!storeId.equals(payment.getStoreId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权查看其他门店的支付单");
        }
        return payment;
    }

    private void requireModifiable(BizOrder order, String action) {
        if (!Integer.valueOf(OrderStatus.PENDING.getCode()).equals(order.getStatus())
                && !Integer.valueOf(OrderStatus.COOKING.getCode()).equals(order.getStatus())) {
            throw orderNotAllowed(order, action);
        }
    }

    private BizException orderNotAllowed(BizOrder order, String action) {
        String label = order == null ? "不存在" : OrderStatus.labelOf(order.getStatus());
        return new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                "订单当前为「" + label + "」，不允许" + action);
    }

    private Long requireStore(LoginUser user) {
        Long storeId = user == null ? null : user.getStoreId();
        if (storeId == null || storeId == 0L) {
            throw new BizException(ErrorCode.FORBIDDEN, "总部账号暂不支持收银台，请用门店账号登录");
        }
        return storeId;
    }

    private BizOrder reloadOrder(Long orderId) {
        return orderMapper.selectById(orderId);
    }

    // ------------------------------------------------------------------ 内部：支付单号与工具

    /** 模拟支付单号：PAY + 毫秒时间戳 + 4 位随机；uk_pay_no 兜底，撞号重试 3 次。 */
    private String nextPayNo() {
        return "PAY" + System.currentTimeMillis()
                + String.format("%04d", ThreadLocalRandom.current().nextInt(10_000));
    }

    private void insertPayment(PaymentRecord payment) {
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                paymentMapper.insert(payment);
                return;
            } catch (DuplicateKeyException e) {
                log.warn("支付单号撞号，重试 payNo={} attempt={}", payment.getPayNo(), attempt + 1);
                payment.setId(null);
                payment.setPayNo(nextPayNo());
            }
        }
        throw new BizException(ErrorCode.ERROR, "支付单号生成失败，请重试");
    }

    private boolean isTableStatus(DiningTable table, DiningTableStatus expected) {
        return Integer.valueOf(expected.getCode()).equals(table.getStatus());
    }

    private DiningTableStatus statusOf(Integer code) {
        for (DiningTableStatus value : DiningTableStatus.values()) {
            if (value.getCode() == (code == null ? -1 : code)) {
                return value;
            }
        }
        throw new BizException(ErrorCode.ERROR, "桌台状态值非法：" + code);
    }

    private String tableStatusLabel(Integer code) {
        try {
            return statusOf(code).getLabel();
        } catch (BizException e) {
            return "未知";
        }
    }

    private String itemLabel(OrderItem item) {
        String skuName = item.getSkuName() == null ? "" : item.getSkuName();
        return skuName.isBlank() ? item.getDishName() : item.getDishName() + "/" + skuName;
    }

    private BigDecimal money(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value).setScale(2, RoundingMode.HALF_UP);
    }
}