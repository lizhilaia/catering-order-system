package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.dto.CustomerOrderCreateRequest;
import com.catering.dto.CustomerOrderVO;
import com.catering.entity.BizOrder;
import com.catering.mapper.BizOrderMapper;
import com.catering.security.GuestContext;
import com.catering.security.LoginUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * 顾客端下单入口：幂等判断、桌台锁、撞单号重试都在这里，写库交给 {@link OrderService} 的事务方法。
 *
 * <h3>为什么拆成两个类</h3>
 * 「提交后才解锁」要求解锁代码在事务方法<b>返回之后</b>执行。若把 @Transactional 与 try/finally 写在同一个类里，
 * 调用的是自己的方法，代理不生效，事务边界与解锁顺序都会错位。拆开后：本类拿锁 → 调另一个 bean 的事务方法
 * （代理生效，返回即已提交或已回滚）→ finally 解锁。
 *
 * <h3>幂等的三层</h3>
 * <ol>
 *   <li>进锁前按 uk_order_idempotent 查一次——绝大多数重复提交在这里直接返回原单；</li>
 *   <li>拿到锁后再查一次——两个同键请求可能同时穿过第一层，锁内复查让它们收敛到同一张单；</li>
 *   <li>唯一索引兜底——插入撞 DuplicateKeyException 时再查一次：查到即为同键并发（返回原单），
 *       查不到说明是订单号撞号（整体重试一次）。</li>
 * </ol>
 * 第 3 层里事务已经回滚，Redis 预扣也已在 {@code afterCompletion} 里回补，重试是干净的从头再来。
 *
 * <h3>幂等键被他桌复用</h3>
 * 同一幂等键只会属于一张桌。查到的订单若桌台对不上，按 4001「幂等键已被占用」拒绝，
 * 既不返回别人的订单，也不覆盖它。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CustomerOrderService {

    /** 抢锁失败提示：不是错误状态，而是「刚才那次还在提交」。 */
    static final String LOCK_BUSY = "订单正在提交，请稍后重试";
    static final String KEY_OCCUPIED = "幂等键已被占用";

    private final BizOrderMapper orderMapper;
    private final OrderService orderService;
    private final TableLockService tableLockService;
    private final PushService pushService;

    public CustomerOrderVO create(CustomerOrderCreateRequest request) {
        return createInternal(GuestContext.storeId(), GuestContext.tableId(), request, null);
    }

    /**
     * 前台开单（I-12）：复用同一套幂等 → 桌台锁 → 撞单号重试 → 事务核心。
     *
     * <p><b>最小重构边界</b>：本方法只把「门店从哪来」与「来源/操作人」参数化；
     * 扫码入口 {@link #create} 仍走同一 {@link #createInternal}，幂等三层、锁时序与
     * 「锁释放后再推 NEW_ORDER」全部不变。
     */
    public CustomerOrderVO createPos(LoginUser actor, Long tableId, CustomerOrderCreateRequest request) {
        Long storeId = actor == null ? null : actor.getStoreId();
        if (storeId == null) {
            throw new BizException(ErrorCode.FORBIDDEN, "总部账号暂不支持收银台，请用门店账号登录");
        }
        return createInternal(storeId, tableId, request, actor);
    }

    private CustomerOrderVO createInternal(Long storeId, Long tableId, CustomerOrderCreateRequest request,
                                           LoginUser actor) {
        String idempotentKey = request.idempotentKey().trim();

        BizOrder existing = findByIdempotentKey(idempotentKey);
        if (existing != null) {
            return replay(existing, storeId, tableId);
        }

        String lockToken = tableLockService.tryLock(storeId, tableId);
        if (lockToken == null) {
            throw new BizException(ErrorCode.PARAM_ERROR, LOCK_BUSY);
        }
        Created result;
        try {
            existing = findByIdempotentKey(idempotentKey);
            result = existing != null
                    ? new Created(existing, false)
                    : createWithOrderNoRetry(storeId, tableId, idempotentKey, request, actor);
        } finally {
            // 事务方法已返回（提交或回滚完成），此时解锁才安全
            tableLockService.unlock(storeId, tableId, lockToken);
        }
        // I-08：锁已释放、事务已提交，只有本次真正新建的单才推 NEW_ORDER；幂等重放一律不推。
        // 推送放在解锁之后：PushService 内部会按 order_id 查明细，不能在持锁期间做这次查询。
        if (result.created()) {
            pushNewOrderSafely(result.order());
        }
        return replay(result.order(), storeId, tableId);
    }

    /**
     * 推送是旁路：这里再包一层 try/catch，保证即使整颗 {@link PushService} bean 坏掉，
     * 下单结果也不受影响（验收 4：消息服务不可用时下单仍成功，仅推送缺失）。
     */
    private void pushNewOrderSafely(BizOrder order) {
        try {
            pushService.pushNewOrder(order);
        } catch (Exception e) {
            log.warn("新订单推送调用异常（已吞掉，不影响下单） orderNo={} err={}", order.getOrderNo(), e.toString());
        }
    }

    /** 本次调用拿到的订单，以及它是不是本次新建的（幂等重放不算）。 */
    private record Created(BizOrder order, boolean created) {
    }

    /**
     * 撞唯一键的统一处理：先按幂等键查——查到就是同键并发，按幂等返回原单；
     * 查不到说明撞的是 uk_order_no（发号播种值落后于库），换号整体重试一次。
     */
    private Created createWithOrderNoRetry(Long storeId, Long tableId, String idempotentKey,
                                           CustomerOrderCreateRequest request, LoginUser actor) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                BizOrder created = actor == null
                        ? orderService.create(storeId, tableId, idempotentKey, request)
                        : orderService.createPos(storeId, tableId, idempotentKey, request, actor);
                return new Created(created, true);
            } catch (DuplicateKeyException e) {
                BizOrder duplicate = findByIdempotentKey(idempotentKey);
                if (duplicate != null) {
                    log.warn("同键并发提交，按幂等返回原单 key={} orderNo={}", idempotentKey, duplicate.getOrderNo());
                    return new Created(duplicate, false);
                }
                if (attempt == 0) {
                    log.warn("订单号撞 uk_order_no，换号重试一次 key={} err={}", idempotentKey, e.getMostSpecificCause().getMessage());
                    continue;
                }
                throw e;
            }
        }
        throw new BizException(ErrorCode.ERROR);
    }

    private BizOrder findByIdempotentKey(String idempotentKey) {
        return orderMapper.selectOne(new LambdaQueryWrapper<BizOrder>()
                .eq(BizOrder::getIdempotentKey, idempotentKey));
    }

    /** 同键重放：只认本桌。桌台不一致说明键被复用，4001 拒绝，不泄露他人订单。 */
    private CustomerOrderVO replay(BizOrder order, Long storeId, Long tableId) {
        if (!storeId.equals(order.getStoreId()) || !tableId.equals(order.getTableId())) {
            throw new BizException(ErrorCode.PARAM_ERROR, KEY_OCCUPIED);
        }
        return toVO(order);
    }

    private CustomerOrderVO toVO(BizOrder order) {
        return new CustomerOrderVO(order.getOrderNo(), order.getStatus(),
                order.getTotalAmount(), order.getPayAmount(), order.getCreatedAt());
    }
}
