package com.catering.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 菜品缓存。缓存分类与菜品列表结果，<b>只存 DTO 的 JSON</b>，不缓存实体。
 *
 * <h3>键设计：店在前，覆盖全部影响结果的参数（四类键）</h3>
 * <pre>
 *   catering:dish:{storeId}:cat                                       后台分类
 *   catering:dish:{storeId}:list:{categoryId}:{pageNum}:{pageSize}:{sort}:{status}  后台列表
 *   catering:customer:dish:{storeId}:{categoryId}                     顾客端列表
 *   catering:customer:cat:{storeId}                                   顾客端分类
 * </pre>
 * 另有 I-06 引入的库存预扣键族 {@code catering:stock:{storeId}:{skuId}}（见 {@link #stockKey}）。
 * 它<b>不属于</b>上面这四类展示缓存：四类键存的是 DTO 视图，失效能重算；库存键存的是可售数量，
 * 清掉只会触发一次从库播种，不能靠「接下来重算」恢复。所以两者失效时机也不同：
 * 下单扣减后只清四类视图键（订单不清库存键），后台改库存/改删停用规格才精确删对应库存键。
 * 顾客端前缀 {@code catering:customer:} 与后台前缀 {@code catering:dish:} 完全分开，
 * 两边键空间不重叠，后台 SCAN 无法误清顾客端键，反之亦然。
 * <p>
 * 页码与页长必须进键——分页接口若只按店与分类做键，第 2 页会读到第 1 页的内容。
 * sort 由 {@code DishSort} 白名单规范化后再入键，非法值在进入缓存前即被 4001 拒绝。
 * status 段（all / 0 / 1）同样影响结果：后台「只看上架」与「不限状态」是两个不同结果集，
 * 少写这一段会让两者互相串数据。
 *
 * <h3>失效：全部集中在 DishCacheEvictor</h3>
 * 本类只负责读写与键名拼装，不做任何删除。删除入口唯一，见 {@link DishCacheEvictor}——
 * 各 Service 不得自己拼 SCAN 模式，否则新增缓存类型时必然漏改一处。
 *
 * <h3>降级与击穿</h3>
 * Redis 任何异常一律 fall through 直查数据库并打 warn，缓存不是唯一数据源，接口不得因此 500。
 * 本轮单机部署，不引入分布式锁（击穿不做互斥重建）；雪崩靠 TTL 抖动，穿透靠空值缓存。
 */
@Slf4j
@Service
public class DishCacheService {

    private static final String PREFIX = "catering:dish:";
    /** 顾客端前缀，与后台 {@link #PREFIX} 不重叠，两边互不污染。 */
    private static final String CUSTOMER_PREFIX = "catering:customer:";
    /** 库存预扣前缀（I-06）：键为 catering:stock:{storeId}:{skuId}，值是剩余可售数量。 */
    private static final String STOCK_PREFIX = "catering:stock:";
    /** 正常 TTL 与抖动幅度：30 分钟 ±10%。 */
    private static final Duration TTL = Duration.ofMinutes(30);
    private static final double JITTER = 0.10;
    /** 空结果短缓存，防止空列表重复穿透。 */
    private static final Duration EMPTY_TTL = Duration.ofSeconds(60);
    private static final long SCAN_BATCH = 500;
    /** 空值缓存的哨兵：存这个字符串表示「这里确实没有数据」。 */
    private static final String EMPTY_SENTINEL = "\u0000EMPTY";

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    public DishCacheService(StringRedisTemplate redis, ObjectMapper objectMapper) {
        this.redis = redis;
        this.objectMapper = objectMapper;
    }

    public String categoryKey(Long storeId) {
        return PREFIX + storeId + ":cat";
    }

    public String listKey(Long storeId, Long categoryId, long pageNum, long pageSize,
                          String sortCode, String statusCode) {
        return PREFIX + storeId + ":list:" + categoryId + ":" + pageNum + ":" + pageSize
                + ":" + sortCode + ":" + statusCode;
    }

    /** 顾客端整店菜单键：不分页，只按店与分类区分；categoryId 为 0 表示全部。 */
    public String customerDishKey(Long storeId, Long categoryId) {
        return CUSTOMER_PREFIX + "dish:" + storeId + ":" + categoryId;
    }

    /** 顾客端分类键。 */
    public String customerCategoryKey(Long storeId) {
        return CUSTOMER_PREFIX + "cat:" + storeId;
    }

    /**
     * 库存预扣键。值与库存表同义（剩余可售数量），由 {@link StockPreDeductService} 读写，
     * 由 {@link DishCacheEvictor} 在后台改库存/改删停用规格时按 skuId 精确删除。
     */
    public String stockKey(Long storeId, Long skuId) {
        return STOCK_PREFIX + storeId + ":" + skuId;
    }

    /**
     * 读缓存。返回 {@link Hit}：命中且非空返回数据；命中空哨兵返回 empty=true 的空结果；
     * 未命中或 Redis 异常返回 null，调用方据此直查数据库。
     */
    public <T> Hit<T> get(String key, TypeReference<T> type) {
        try {
            String raw = redis.opsForValue().get(key);
            if (raw == null) {
                return null;
            }
            if (EMPTY_SENTINEL.equals(raw)) {
                return Hit.emptyHit();
            }
            log.debug("菜品缓存命中 key={}", key);
            return Hit.of(objectMapper.readValue(raw, type));
        } catch (Exception e) {
            log.warn("菜品缓存读取失败，降级直查数据库 key={} err={}", key, e.toString());
            return null;
        }
    }

    /** 写缓存。empty 为 true 时按 60 秒短存；否则 TTL 带 ±10% 抖动。 */
    public void put(String key, Object value, boolean empty) {
        try {
            String raw = empty ? EMPTY_SENTINEL : objectMapper.writeValueAsString(value);
            redis.opsForValue().set(key, raw, empty ? EMPTY_TTL : jittered(TTL));
        } catch (Exception e) {
            log.warn("菜品缓存写入失败，忽略并继续返回数据库结果 key={} err={}", key, e.toString());
        }
    }

    /**
     * 清除一批键。只供 {@link DishCacheEvictor} 调用：SCAN 模式与键清单都归它管，
     * 其他类不得自行拼模式删键。失败只记日志，不影响业务返回，也不抛给调用方。
     */
    void deleteKeys(List<String> keys, String scene) {
        if (keys == null || keys.isEmpty()) {
            return;
        }
        try {
            redis.delete(keys);
            log.info("菜品缓存已清除 scene={} 删除键数={}", scene, keys.size());
        } catch (Exception e) {
            log.warn("菜品缓存清除失败（不影响业务返回） scene={} err={}", scene, e.toString());
        }
    }

    /**
     * 按模式 SCAN 出全部匹配键。前缀带结尾冒号，<b>不写成 {@code *{storeId}*}</b>——
     * 否则清店铺 1 会误伤店铺 11；使用 SCAN 而非 KEYS，避免阻塞 Redis。
     * Redis 异常返回 null（调用方据此跳过），与读缓存的降级口径一致。
     */
    java.util.Set<String> scanKeys(String prefix, String scene) {
        java.util.Set<String> keys = new java.util.LinkedHashSet<>();
        try (Cursor<String> cursor = redis.scan(
                ScanOptions.scanOptions().match(prefix + "*").count(SCAN_BATCH).build())) {
            while (cursor.hasNext()) {
                String key = cursor.next();
                // 二次确认前缀，杜绝 MATCH 语义意外命中别家店铺（如 1 与 11）
                if (key.startsWith(prefix)) {
                    keys.add(key);
                }
            }
            return keys;
        } catch (Exception e) {
            log.warn("菜品缓存扫描失败（不影响业务返回） scene={} prefix={} err={}", scene, prefix, e.toString());
            return null;
        }
    }

    /** 缓存读取结果：空集合与未命中要分开，空集合仍算命中。 */
    public record Hit<T>(T data, boolean empty) {
        static <T> Hit<T> of(T data) {
            return new Hit<>(data, false);
        }

        static <T> Hit<T> emptyHit() {
            return new Hit<>(null, true);
        }
    }

    private static Duration jittered(Duration base) {
        double factor = 1 + ThreadLocalRandom.current().nextDouble(-JITTER, JITTER);
        return Duration.ofMillis(Math.round(base.toMillis() * factor));
    }
}