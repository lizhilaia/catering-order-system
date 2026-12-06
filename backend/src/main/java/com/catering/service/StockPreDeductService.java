package com.catering.service;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 库存预扣：下单时以规格为单位，在 Redis 上一次性原子完成「先全检、后统一扣减」（任务书 4.4）。
 *
 * <h3>键与值</h3>
 * 键 {@code catering:stock:{storeId}:{skuId}}，值是<b>剩余可售数量</b>。键不存在时按库内现值播种
 * （SET NX），1 小时过期——过期不影响正确性，下一次下单会重新从库里播种。
 *
 * <h3>为什么用一个 Lua 脚本而不是逐个 DECRBY</h3>
 * 逐行扣减时若第 3 行不足，前两行已经扣掉了，要么逐行回补（容易漏、容易回补成负数），
 * 要么带着半截状态继续走。脚本先遍历全部键做检查，全部通过才统一 DECRBY，
 * 因此「整单失败时 Redis 上没有任何一行被扣过」，回补逻辑只需要处理<b>脚本成功但事务回滚</b>这一种情况。
 *
 * <h3>它与数据库条件扣减的分工</h3>
 * Redis 是快路上的闸门，{@code dish_sku.stock >= quantity} 的条件更新才是硬保证。
 * Redis 允许但库内不够时按 4003 处理并回滚；两边不一致以库为准。
 *
 * <h3>fail-closed</h3>
 * Redis 任何异常直接 5000，不做「无锁无预扣直连数据库」的降级——降级路径会让并发窗口绕过预扣，
 * 与防超卖的目标相悖（这是 I-06 与 I-04 缓存降级口径的有意区别）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StockPreDeductService {

    /** 播种键的 TTL。过期只影响一次冷启动，不影响正确性。 */
    private static final Duration KEY_TTL = Duration.ofHours(1);

    /**
     * 返回 0 表示整单扣减成功；返回 i（1 起）表示第 i 个键不足，此时<b>一个都没有扣</b>；
     * 返回 -1 表示键在播种与执行之间消失（TTL 到期），需要重新播种再试一次。
     */
    private static final DefaultRedisScript<Long> PREDUCT_SCRIPT = new DefaultRedisScript<>("""
            local n = #KEYS
            for i = 1, n do
              local cur = redis.call('GET', KEYS[i])
              if cur == false then return -1 end
              if tonumber(cur) < tonumber(ARGV[i]) then return i end
            end
            for i = 1, n do
              redis.call('DECRBY', KEYS[i], ARGV[i])
            end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;
    private final DishCacheService cache;

    /**
     * 预扣一行或多行库存。同类规格（同一 skuId）出现多次时由调用方先行合并，
     * 本方法按传入顺序处理，不负责合并。
     *
     * @param storeId 门店标识
     * @param lines   明细，包含 skuId、数量、库内现值（用于播种）与可读标签（仅用于日志）
     * @throws BizException 4003 库存不足；5000 Redis 不可用
     */
    public void preDeduct(Long storeId, List<Deduction> lines) {
        if (lines == null || lines.isEmpty()) {
            return;
        }
        List<String> keys = lines.stream().map(line -> cache.stockKey(storeId, line.skuId())).toList();
        List<String> args = lines.stream().map(line -> String.valueOf(line.quantity())).toList();

        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                // SET NX 播种：键已存在时不会覆盖别处已经扣过的值
                for (int i = 0; i < lines.size(); i++) {
                    redis.opsForValue().setIfAbsent(keys.get(i), String.valueOf(lines.get(i).dbStock()), KEY_TTL);
                }
                Long result = redis.execute(PREDUCT_SCRIPT, keys, args.toArray());
                if (result != null && result == -1L) {
                    log.warn("库存预扣键在执行前过期，重新播种后重试 storeId={} 第{}次", storeId, attempt + 1);
                    continue;
                }
                if (result != null && result > 0) {
                    Deduction shortfall = lines.get((int) (result - 1));
                    log.warn("库存预扣不足 storeId={} skuId={} 需要={} 标签={}",
                            storeId, shortfall.skuId(), shortfall.quantity(), shortfall.label());
                    throw new BizException(ErrorCode.STOCK_NOT_ENOUGH);
                }
                if (result == null || result != 0L) {
                    throw new BizException(ErrorCode.ERROR);
                }
                return;
            }
            throw new BizException(ErrorCode.ERROR);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.error("库存预扣失败，按 fail-closed 拒绝本次下单 storeId={}", storeId, e);
            throw new BizException(ErrorCode.ERROR);
        }
    }

    /**
     * 回补本次已预扣的数量。只在下单事务回滚时调用（提交成功不回补）。
     * <p>
     * 回补失败只记 warn：此时事务已经回滚、订单没有落库，Redis 值会偏高，
     * 偏高的后果是「预扣放行、数据库条件更新再拒绝」，不会超卖；等键过期或后台改库存时会重新对齐。
     */
    public void restore(Long storeId, List<Deduction> lines) {
        if (lines == null || lines.isEmpty()) {
            return;
        }
        for (Deduction line : lines) {
            String key = cache.stockKey(storeId, line.skuId());
            try {
                redis.opsForValue().increment(key, line.quantity());
            } catch (Exception e) {
                log.warn("库存预扣回补失败 storeId={} skuId={} 数量={} err={}",
                        storeId, line.skuId(), line.quantity(), e.toString());
            }
        }
    }

    /**
     * 一行预扣。同一 skuId 多次出现时由 {@link #merge} 合并。
     *
     * @param dbStock 下单时读到的库内库存，仅用于冷启动播种
     */
    public record Deduction(Long skuId, int quantity, int dbStock, String label) {
    }

    /** 按 skuId 合并数量，保持首次出现顺序；重复行（同菜同规格分两行加购）必须合并后再预扣。 */
    public static List<Deduction> merge(List<Deduction> lines) {
        Map<Long, Deduction> merged = new LinkedHashMap<>();
        for (Deduction line : lines) {
            merged.merge(line.skuId(), line, (a, b) -> new Deduction(a.skuId(),
                    a.quantity() + b.quantity(), Math.min(a.dbStock(), b.dbStock()), a.label()));
        }
        return new ArrayList<>(merged.values());
    }
}
