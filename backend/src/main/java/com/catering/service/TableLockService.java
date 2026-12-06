package com.catering.service;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * 桌台锁：同一桌台的提交请求串行化，避免连点或并发双发各扣一次库存（任务书 4.4）。
 *
 * <h3>为什么是 Redis 锁而不是数据库行锁</h3>
 * 任务书要求「同一桌台的提交请求加分布式锁」，且本项目的下单链路本身已依赖 Redis 做库存预扣
 * （Redis 故障时整体 fail-closed），锁放在同一层不会引入新的失败模式；相比 {@code SELECT ... FOR UPDATE}
 * 也不会把行锁一直攥到整个订单事务结束。
 *
 * <h3>三条纪律</h3>
 * <ol>
 *   <li>加锁用 {@code SET key token NX PX}，token 为本次请求独有；</li>
 *   <li>解锁走 Lua「值相等才删」，避免锁过期后被别的请求续上、自己却把人家的锁删了；</li>
 *   <li>解锁发生在<b>事务提交或回滚之后</b>（由 {@link CustomerOrderService} 的 finally 保证），
 *       提交前就解锁会让并发的第二单读到尚未提交的库存。</li>
 * </ol>
 * TTL 只是兜底：进程崩溃来不及解锁时，10 秒后锁自然消失，不会把桌台永久锁死。
 * 加锁本身失败（Redis 不可用）按 fail-closed 返回 5000，不做无锁降级。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TableLockService {

    private static final String PREFIX = "catering:lock:table:";
    private static final Duration TTL = Duration.ofSeconds(10);

    /** 释放锁：只删自己持有的那把。 */
    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;

    /** 锁键。公开静态方法，测试与运维排查用同一个拼法。 */
    public static String lockKey(Long storeId, Long tableId) {
        return PREFIX + storeId + ":" + tableId;
    }

    /**
     * 尝试加锁。
     *
     * @return 本次请求的锁令牌；返回 null 表示该桌台已有提交在处理中
     * @throws BizException Redis 不可用（5000）
     */
    public String tryLock(Long storeId, Long tableId) {
        String token = UUID.randomUUID().toString();
        try {
            Boolean acquired = redis.opsForValue().setIfAbsent(lockKey(storeId, tableId), token, TTL);
            return Boolean.TRUE.equals(acquired) ? token : null;
        } catch (Exception e) {
            log.error("桌台锁获取失败，按 fail-closed 拒绝本次提交 storeId={} tableId={}", storeId, tableId, e);
            throw new BizException(ErrorCode.ERROR);
        }
    }

    /**
     * 释放锁。失败只记 warn 不抛：TTL 兜底，业务结果已经落库，不能因为释放失败把成功订单变成 500。
     */
    public void unlock(Long storeId, Long tableId, String token) {
        if (token == null) {
            return;
        }
        try {
            redis.execute(UNLOCK_SCRIPT, List.of(lockKey(storeId, tableId)), token);
        } catch (Exception e) {
            log.warn("桌台锁释放失败，等待 TTL 自然过期 storeId={} tableId={} err={}",
                    storeId, tableId, e.toString());
        }
    }
}
