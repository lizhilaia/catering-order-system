package com.catering.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 菜品域缓存失效的唯一入口。分类、菜品、SKU、库存的任何写操作都只调这里，
 * 各 Service 不自行拼 SCAN 模式——失效模式集中一处，新增缓存类型时不会漏改某条写路径。
 *
 * <h3>四类视图键与三条清除模式</h3>
 * <pre>
 *   catering:dish:{storeId}:cat                              ← 精确 DEL（分类键）
 *   catering:dish:{storeId}:list:...                         ← SCAN catering:dish:{storeId}:list:*
 *   catering:customer:dish:{storeId}:{categoryId}            ← SCAN catering:customer:dish:{storeId}:*
 *   catering:customer:cat:{storeId}                          ← 精确 DEL（分类键）
 * </pre>
 * 三个模式都写成「前缀 + 结尾冒号 + *」，**不写 {@code *{storeId}*}**——否则清店铺 1 会误伤店铺 11；
 * 一律 SCAN 而非 KEYS，避免阻塞 Redis。
 *
 * <h3>库存预扣键（I-06）不在这四类里</h3>
 * {@code catering:stock:{storeId}:{skuId}} 存的是可售数量，不是可重算的视图：
 * <ul>
 *   <li><b>下单扣减后</b>只清四类视图键（后台列表里有库存与 soldOut，会脏），
 *       库存键本身就是刚扣过的值，删了反而要重新播种，所以订单路径调 {@link #onStockChanged(Long)}；</li>
 *   <li><b>后台改库存、改/删/停用规格</b>时通过带 skuId 的重载精确 DEL 对应库存键，
 *       否则顾客端会拿着旧值判断「还有货」直到键过期。</li>
 * </ul>
 *
 * <h3>为什么每组都清同一套四类键</h3>
 * 分类缓存里有 dishCount，它是 dish 表的派生值：菜品增删改若不同步清 :cat，后台分类页会显示
 * 最多 30 分钟前的数量。这种「看着像对、其实错了」的数比过期价更难被发现，故当前不按改动类型
 * 拆分清除范围——四类键一律清，少一处判断就少一处漏。
 * 将来真出现「某类改动不需要清某类键」的场景再放开，放开时必须同时改本类与 README 7.10 的清单。
 *
 * <h3>时机</h3>
 * 一律在事务提交后（afterCommit）执行：提交前清，并发读会把回滚前的脏数据写回缓存。
 * 无事务时立即执行。Redis 异常只记 warn，不影响业务返回。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DishCacheEvictor {

    /** 被改动的数据类型。目前每组都清同一套四类键，分组只为将来放开时留出明确的落点。 */
    public enum ChangeType {
        CATEGORY("分类"),
        DISH("菜品"),
        SKU("规格"),
        STOCK("库存");

        private final String label;

        ChangeType(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    private final DishCacheService cache;

    /** 分类写操作后调用：新增、改名、排序、启停、删除。 */
    public void onCategoryChanged(Long storeId) {
        evictAfterCommit(storeId, ChangeType.CATEGORY, List.of());
    }

    /** 菜品写操作后调用（新增）：没有存量库存键需要清。 */
    public void onDishChanged(Long storeId) {
        evictAfterCommit(storeId, ChangeType.DISH, List.of());
    }

    /**
     * 菜品写操作后调用（全量保存、上下架、删除）：除四类视图键外，精确删这些规格的库存键。
     * 全量保存会覆盖规格库存，删除菜品会让规格一并逻辑删除，两种情况下旧库存键都不能留。
     */
    public void onDishChanged(Long storeId, Collection<Long> affectedSkuIds) {
        evictAfterCommit(storeId, ChangeType.DISH, stockKeys(storeId, affectedSkuIds));
    }

    /** 规格写操作后调用（新增规格）：新规格尚无库存键，只需清清视图。 */
    public void onSkuChanged(Long storeId) {
        evictAfterCommit(storeId, ChangeType.SKU, List.of());
    }

    /** 规格写操作后调用（修改、删除、停用）：精确删该规格的库存键。 */
    public void onSkuChanged(Long storeId, Long skuId) {
        evictAfterCommit(storeId, ChangeType.SKU, stockKeys(storeId, skuId == null ? List.of() : List.of(skuId)));
    }

    /**
     * 库存发生变化后调用。
     * <p>
     * <b>不带 skuId 的重载给下单用</b>：只清四类视图键（后台列表里的库存与 soldOut 会脏），
     * 库存预扣键本身已经是扣减后的值，不删。
     */
    public void onStockChanged(Long storeId) {
        evictAfterCommit(storeId, ChangeType.STOCK, List.of());
    }

    /** <b>带 skuId 的重载给后台调库存用</b>：四类视图键 + 该规格的库存键。 */
    public void onStockChanged(Long storeId, Long skuId) {
        evictAfterCommit(storeId, ChangeType.STOCK, stockKeys(storeId, skuId == null ? List.of() : List.of(skuId)));
    }

    /** 立即清除（无事务场景或测试直接调用）。 */
    public void evictNow(Long storeId, ChangeType type) {
        if (storeId == null) {
            return;
        }
        evictAll(storeId, type, List.of());
    }

    private void evictAfterCommit(Long storeId, ChangeType type, List<String> extraKeys) {
        if (storeId == null) {
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            evictAll(storeId, type, extraKeys);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                evictAll(storeId, type, extraKeys);
            }
        });
    }

    private List<String> stockKeys(Long storeId, Collection<Long> skuIds) {
        if (storeId == null || skuIds == null || skuIds.isEmpty()) {
            return List.of();
        }
        return skuIds.stream().filter(java.util.Objects::nonNull)
                .map(skuId -> cache.stockKey(storeId, skuId)).toList();
    }

    /**
     * 一次清掉该店四类视图键，外加调用方指定的精确键（目前只有库存键）。
     * 两条 SCAN 模式各自收集后统一删除，两个分类键与额外精确键一起 DEL。
     * 日志打印每条模式的匹配键数与合计，便于在交接卡里贴出「键存在 → 键消失」的实测记录。
     */
    private void evictAll(Long storeId, ChangeType type, List<String> extraKeys) {
        String backendListPrefix = "catering:dish:" + storeId + ":list:";
        String customerDishPrefix = "catering:customer:dish:" + storeId + ":";
        Set<String> toDelete = new LinkedHashSet<>();

        Set<String> backendList = cache.scanKeys(backendListPrefix, type.label() + "/后台列表");
        if (backendList != null) {
            toDelete.addAll(backendList);
        }
        Set<String> customerList = cache.scanKeys(customerDishPrefix, type.label() + "/顾客端列表");
        if (customerList != null) {
            toDelete.addAll(customerList);
        }
        // 两个分类键精确 DEL：它们不带列表参数，按模式扫会漏，必须单独算进来
        toDelete.add(cache.categoryKey(storeId));
        toDelete.add(cache.customerCategoryKey(storeId));
        toDelete.addAll(extraKeys);

        List<String> keys = new ArrayList<>(toDelete);
        cache.deleteKeys(keys, type.label());
        log.info("菜品缓存失效 storeId={} type={} 清除模式A catering:dish:{}:list:* 命中={} "
                        + "清除模式B catering:customer:dish:{}:* 命中={} 精确DEL 分类键两个 库存键={} 合计键={}",
                storeId, type.label(), storeId,
                backendList == null ? "SCAN失败" : backendList.size(),
                storeId, customerList == null ? "SCAN失败" : customerList.size(),
                extraKeys.size(), keys.size());
    }
}