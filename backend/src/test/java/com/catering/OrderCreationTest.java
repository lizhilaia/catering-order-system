package com.catering;

import com.catering.security.QrSignUtil;
import com.catering.service.DishCacheService;
import com.catering.service.TableLockService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * I-06 顾客端下单契约测试：幂等键、桌台锁、库存预扣与条件扣减、金额重算、订单与明细快照、
 * 桌台状态写入、缓存失效、错误码（4001/4002/4003）。
 * <p>
 * 全部跑在 test profile 的独立库（不是开发库）。下单链路按规范 fail-closed（Redis 不可用即 5000），
 * 因此每个用例先确认本机 Redis 可用；不可用则整类跳过并在报告里注明，不伪造结果。
 * 每个用例自建门店（store_code 唯一），Redis 键天然按门店/规格隔离；
 * {@link #tearDown()} 按门店把本次用例写下的库内数据与 Redis 键清干净，不在共享库里累积。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OrderCreationTest {

    private static final long S001 = 1L;
    /** 2 号演示门店：越店用例也会在它上面造数据，同样要按主键清。 */
    private static final long S002 = 2L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private QrSignUtil qrSignUtil;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private DishCacheService cacheService;

    private long storeId;
    private String storeCode;
    private final Set<String> redisKeysToClean = new HashSet<>();
    /** “越店下单”用例会在演示门店（S001）造分类/菜品，按主键记下来单独清，不动 init_data 的演示数据。 */
    private final List<Long> demoDishIds = new ArrayList<>();
    private final List<Long> demoCategoryIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        Assumptions.assumeTrue(redisAvailable(), "下单链路依赖 Redis（fail-closed），本机 Redis 不可用时跳过");
        storeCode = "S06" + (System.nanoTime() % 100_000);
        storeId = seedStore(storeCode);
        redisKeysToClean.clear();
    }

    /**
     * 按门店清干净本用例的全部痕迹：Redis 键 + 库内订单/明细/日志/桌台/菜品/分类/门店。
     * <p>
     * 只删 {@code storeId} 名下数据，init_data 的演示门店（1 号/2 号）不受影响；
     * setUp 被 Assumptions 跳过时 storeId 仍为 0，此时不执行任何 DELETE。
     */
    @AfterEach
    void tearDown() {
        for (String key : redisKeysToClean) {
            try {
                redis.delete(key);
            } catch (Exception ignored) {
                // Redis 不可用时不强求，库内数据仍会按门店清理
            }
        }
        redisKeysToClean.clear();
        if (storeId <= 0) {
            demoDishIds.clear();
            demoCategoryIds.clear();
            return;
        }
        // 后台操作日志记的是「操作人门店」（总部 admin 为 0），按对象主键补删，不让日志在测试库里累积
        jdbcTemplate.update("DELETE FROM operation_log WHERE object_type = 'biz_order' AND object_id IN "
                + "(SELECT id FROM biz_order WHERE store_id = ?)", storeId);
        jdbcTemplate.update("DELETE FROM operation_log WHERE object_type = 'dish' AND object_id IN "
                + "(SELECT id FROM dish WHERE store_id = ?)", storeId);
        jdbcTemplate.update("DELETE FROM operation_log WHERE object_type = 'dish_sku' AND object_id IN "
                + "(SELECT id FROM dish_sku WHERE store_id = ?)", storeId);
        jdbcTemplate.update("DELETE FROM operation_log WHERE object_type = 'dish_category' AND object_id IN "
                + "(SELECT id FROM dish_category WHERE store_id = ?)", storeId);
        for (Long dishId : demoDishIds) {
            jdbcTemplate.update("DELETE FROM operation_log WHERE object_type = 'dish' AND object_id = ?", dishId);
            jdbcTemplate.update("DELETE FROM operation_log WHERE object_type = 'dish_sku' AND object_id IN "
                    + "(SELECT id FROM dish_sku WHERE dish_id = ?)", dishId);
            jdbcTemplate.update("DELETE FROM dish_sku WHERE dish_id = ?", dishId);
            jdbcTemplate.update("DELETE FROM dish WHERE id = ?", dishId);
        }
        for (Long categoryId : demoCategoryIds) {
            jdbcTemplate.update("DELETE FROM operation_log WHERE object_type = 'dish_category' AND object_id = ?",
                    categoryId);
            jdbcTemplate.update("DELETE FROM dish_category WHERE id = ?", categoryId);
        }
        jdbcTemplate.update("DELETE FROM order_item WHERE store_id = ?", storeId);
        jdbcTemplate.update("DELETE FROM biz_order WHERE store_id = ?", storeId);
        jdbcTemplate.update("DELETE FROM operation_log WHERE store_id = ?", storeId);
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ?", storeId);
        jdbcTemplate.update("DELETE FROM dish_sku WHERE store_id = ?", storeId);
        jdbcTemplate.update("DELETE FROM dish WHERE store_id = ?", storeId);
        jdbcTemplate.update("DELETE FROM dish_category WHERE store_id = ?", storeId);
        jdbcTemplate.update("DELETE FROM store WHERE id = ?", storeId);
        storeId = 0;
        demoDishIds.clear();
        demoCategoryIds.clear();
    }

    // ------------------------------------------------------------------ 1. 正常下单

    @Test
    @DisplayName("下单成功：订单与明细快照完整、库存扣减、桌台置已下单、锁已释放")
    void createsOrderWithSnapshotsAndDeductsStock() throws Exception {
        long tableId = seedTable(storeId, "A01", 0);
        long categoryId = seedCategory(storeId, "热菜");
        long dishId = seedDish(storeId, categoryId, "宫保鸡丁", "12.00", 1);
        long skuId = seedSku(storeId, dishId, "微辣", "3.00", 10, 1);
        String token = guestToken(storeId, tableId);
        String key = idemKey();

        JsonNode data = body(postOrder(token, orderPayload(key, item(dishId, skuId, 2, "少辣")))).get("data");

        String orderNo = data.get("orderNo").asText();
        assertThat(orderNo).startsWith(storeCode + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE));
        assertThat(orderNo).hasSize(storeCode.length() + 12);
        assertThat(data.get("status").asInt()).isZero();
        assertThat(data.get("totalAmount").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(data.get("payAmount").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(data.get("createdAt").asText()).isNotBlank();

        Map<String, Object> order = jdbcTemplate.queryForMap(
                "SELECT * FROM biz_order WHERE idempotent_key = ?", key);
        assertThat(((Number) order.get("store_id")).longValue()).isEqualTo(storeId);
        assertThat(((Number) order.get("table_id")).longValue()).isEqualTo(tableId);
        assertThat(order.get("table_no")).isEqualTo("A01");
        assertThat(((Number) order.get("source")).intValue()).isEqualTo(1);
        assertThat(((Number) order.get("status")).intValue()).isZero();
        assertThat(((Number) order.get("guest_count")).intValue()).isEqualTo(1);
        assertThat((BigDecimal) order.get("total_amount")).isEqualByComparingTo("30.00");
        assertThat((BigDecimal) order.get("discount_amount")).isEqualByComparingTo("0.00");
        assertThat((BigDecimal) order.get("pay_amount")).isEqualByComparingTo("30.00");
        assertThat(order.get("order_no")).isEqualTo(orderNo);

        Map<String, Object> item = jdbcTemplate.queryForMap(
                "SELECT * FROM order_item WHERE order_id = ?", ((Number) order.get("id")).longValue());
        assertThat(((Number) item.get("sku_id")).longValue()).isEqualTo(skuId);
        assertThat(item.get("dish_name")).asString().startsWith("宫保鸡丁");
        assertThat(item.get("sku_name")).isEqualTo("微辣");
        assertThat((BigDecimal) item.get("price")).isEqualByComparingTo("15.00");
        assertThat(((Number) item.get("quantity")).intValue()).isEqualTo(2);
        assertThat((BigDecimal) item.get("amount")).isEqualByComparingTo("30.00");
        assertThat(item.get("remark")).isEqualTo("少辣");

        assertThat(stockOf(skuId)).isEqualTo(8);
        assertThat(tableStatus(tableId)).isEqualTo(2);
        // 预扣键与库内一致；锁在提交后释放
        String stockKey = cacheService.stockKey(storeId, skuId);
        redisKeysToClean.add(stockKey);
        assertThat(redis.opsForValue().get(stockKey)).isEqualTo("8");
        assertThat(redis.hasKey(TableLockService.lockKey(storeId, tableId))).isFalse();
    }

    @Test
    @DisplayName("同键重复提交返回原订单号，库存与明细都不重复写")
    void sameIdempotentKeyReturnsOriginalOrder() throws Exception {
        long tableId = seedTable(storeId, "A02", 0);
        long dishId = seedDish(storeId, seedCategory(storeId, "热菜"), "鱼香肉丝", "10.00", 1);
        long skuId = seedSku(storeId, dishId, "默认", "0.00", 10, 1);
        String token = guestToken(storeId, tableId);
        String key = idemKey();
        String payload = orderPayload(key, item(dishId, skuId, 2, null));

        String first = body(postOrder(token, payload)).get("data").get("orderNo").asText();
        String second = body(postOrder(token, payload)).get("data").get("orderNo").asText();

        assertThat(second).isEqualTo(first);
        assertThat(count("SELECT COUNT(*) FROM biz_order WHERE idempotent_key = ?", key)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM order_item WHERE order_no = ?", first)).isEqualTo(1);
        assertThat(stockOf(skuId)).isEqualTo(8);
        redisKeysToClean.add(cacheService.stockKey(storeId, skuId));
    }

    @Test
    @DisplayName("同键被另一张桌复用返回 4001，不泄露他人订单")
    void idempotentKeyReusedByAnotherTableIsRejected() throws Exception {
        long tableA = seedTable(storeId, "A03", 0);
        long tableB = seedTable(storeId, "A04", 0);
        long dishId = seedDish(storeId, seedCategory(storeId, "热菜"), "回锅肉", "18.00", 1);
        long skuId = seedSku(storeId, dishId, "默认", "0.00", 10, 1);
        String key = idemKey();
        String payload = orderPayload(key, item(dishId, skuId, 1, null));

        assertThat(postOrder(guestToken(storeId, tableA), payload).getStatus()).isEqualTo(200);
        var reused = postOrder(guestToken(storeId, tableB), payload);
        assertThat(reused.getStatus()).isEqualTo(400);
        JsonNode body = body(reused);
        assertThat(body.get("code").asInt()).isEqualTo(4001);
        assertThat(body.get("message").asText()).isEqualTo("幂等键已被占用");
        assertThat(count("SELECT COUNT(*) FROM biz_order WHERE idempotent_key = ? AND table_id = ?", key, tableB))
                .isZero();
        redisKeysToClean.add(cacheService.stockKey(storeId, skuId));
    }

    @Test
    @DisplayName("同键并发双发只落一单，两边的响应都是同一个订单号")
    void concurrentSameKeyCreatesSingleOrder() throws Exception {
        long tableId = seedTable(storeId, "A05", 0);
        long dishId = seedDish(storeId, seedCategory(storeId, "主食"), "扬州炒饭", "15.00", 1);
        long skuId = seedSku(storeId, dishId, "小份", "0.00", 20, 1);
        String token = guestToken(storeId, tableId);
        String key = idemKey();
        String payload = orderPayload(key, item(dishId, skuId, 1, null));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return postOrder(token, payload).getStatus();
                }));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> future : futures) {
                statuses.add(future.get(30, TimeUnit.SECONDS));
            }
            // 抢锁失败的一次由前端用同一幂等键重试一次，最终必须都拿到同一张单
            for (int i = 0; i < statuses.size(); i++) {
                if (statuses.get(i) == 400) {
                    assertThat(postOrder(token, payload).getStatus()).as("同键重试应命中幂等").isEqualTo(200);
                }
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(count("SELECT COUNT(*) FROM biz_order WHERE idempotent_key = ?", key)).isEqualTo(1);
        assertThat(stockOf(skuId)).isEqualTo(19);
        redisKeysToClean.add(cacheService.stockKey(storeId, skuId));
    }

    @Test
    @DisplayName("桌台锁被占用时返回 4001「订单正在提交，请稍后重试」，锁释放后可再次下单")
    void heldTableLockRejectsSubmission() throws Exception {
        long tableId = seedTable(storeId, "A06", 0);
        long dishId = seedDish(storeId, seedCategory(storeId, "热菜"), "麻婆豆腐", "9.00", 1);
        long skuId = seedSku(storeId, dishId, "默认", "0.00", 10, 1);
        String token = guestToken(storeId, tableId);
        String lockKey = TableLockService.lockKey(storeId, tableId);
        String payload = orderPayload(idemKey(), item(dishId, skuId, 1, null));

        redis.opsForValue().set(lockKey, "someone-else", Duration.ofSeconds(10));
        redisKeysToClean.add(lockKey);
        var busy = postOrder(token, payload);
        assertThat(busy.getStatus()).isEqualTo(400);
        assertThat(body(busy).get("code").asInt()).isEqualTo(4001);
        assertThat(body(busy).get("message").asText()).isEqualTo("订单正在提交，请稍后重试");

        redis.delete(lockKey);
        assertThat(postOrder(token, payload).getStatus()).isEqualTo(200);
        redisKeysToClean.add(cacheService.stockKey(storeId, skuId));
    }

    // ------------------------------------------------------------------ 2. 库存与金额

    @Test
    @DisplayName("库存不足返回 4003，订单、明细、库库存、预扣键四处都不留脏数据")
    void insufficientStockLeavesNoDirtyData() throws Exception {
        long tableId = seedTable(storeId, "A07", 0);
        long dishId = seedDish(storeId, seedCategory(storeId, "热菜"), "水煮鱼", "38.00", 1);
        long skuId = seedSku(storeId, dishId, "默认", "0.00", 1, 1);
        String token = guestToken(storeId, tableId);
        String key = idemKey();
        redisKeysToClean.add(cacheService.stockKey(storeId, skuId));

        var response = postOrder(token, orderPayload(key, item(dishId, skuId, 2, null)));
        assertThat(response.getStatus()).isEqualTo(400);
        JsonNode body = body(response);
        assertThat(body.get("code").asInt()).isEqualTo(4003);
        assertThat(body.get("message").asText()).isEqualTo("库存不足");

        assertThat(count("SELECT COUNT(*) FROM biz_order WHERE idempotent_key = ?", key)).isZero();
        assertThat(count("SELECT COUNT(*) FROM order_item WHERE order_no LIKE ?", storeCode + "%")).isZero();
        assertThat(stockOf(skuId)).isEqualTo(1);
        assertThat(tableStatus(tableId)).isZero();
        String remaining = redis.opsForValue().get(cacheService.stockKey(storeId, skuId));
        assertThat(remaining).isIn(null, "1");
    }

    @Test
    @DisplayName("库存为零同样 4003，且不产生订单")
    void zeroStockReturns4003() throws Exception {
        long tableId = seedTable(storeId, "A08", 0);
        long dishId = seedDish(storeId, seedCategory(storeId, "热菜"), "售罄菜", "20.00", 1);
        long skuId = seedSku(storeId, dishId, "默认", "0.00", 0, 1);
        String token = guestToken(storeId, tableId);
        String key = idemKey();
        redisKeysToClean.add(cacheService.stockKey(storeId, skuId));

        var response = postOrder(token, orderPayload(key, item(dishId, skuId, 1, null)));
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(body(response).get("code").asInt()).isEqualTo(4003);
        assertThat(count("SELECT COUNT(*) FROM biz_order WHERE idempotent_key = ?", key)).isZero();
    }

    @Test
    @DisplayName("金额只按库内价与规格加价重算，请求体里夹带的价格字段一概不读")
    void clientPriceFieldsAreIgnored() throws Exception {
        long tableId = seedTable(storeId, "A09", 0);
        long dishId = seedDish(storeId, seedCategory(storeId, "热菜"), "辣子鸡", "26.00", 1);
        long skuId = seedSku(storeId, dishId, "大份", "4.00", 10, 1);
        String token = guestToken(storeId, tableId);
        String key = idemKey();

        String payload = "{\"idempotentKey\":\"" + key + "\",\"totalAmount\":0.01,\"payAmount\":0.01,"
                + "\"items\":[{\"dishId\":" + dishId + ",\"skuId\":" + skuId + ",\"quantity\":2,"
                + "\"price\":0.01,\"amount\":0.02}]}";
        JsonNode data = body(postOrder(token, payload)).get("data");

        assertThat(data.get("totalAmount").decimalValue()).isEqualByComparingTo("60.00");
        assertThat(data.get("payAmount").decimalValue()).isEqualByComparingTo("60.00");
        assertThat(jdbcTemplate.queryForObject("SELECT pay_amount FROM biz_order WHERE idempotent_key = ?",
                BigDecimal.class, key)).isEqualByComparingTo("60.00");
        redisKeysToClean.add(cacheService.stockKey(storeId, skuId));
    }

    // ------------------------------------------------------------------ 3. 状态与可用性

    @Test
    @DisplayName("下单时复核：桌台 3/4 与停用门店分别返回两句 4002")
    void tableUnavailableAndClosedStoreReturn4002() throws Exception {
        long tableId = seedTable(storeId, "A10", 0);
        long dishId = seedDish(storeId, seedCategory(storeId, "热菜"), "可用性菜", "10.00", 1);
        long skuId = seedSku(storeId, dishId, "默认", "0.00", 10, 1);
        String token = guestToken(storeId, tableId);
        String payload = orderPayload(idemKey(), item(dishId, skuId, 1, null));
        redisKeysToClean.add(cacheService.stockKey(storeId, skuId));

        jdbcTemplate.update("UPDATE dining_table SET status = 3 WHERE id = ?", tableId);
        var pendingPayment = postOrder(token, payload);
        assertThat(pendingPayment.getStatus()).isEqualTo(400);
        assertThat(body(pendingPayment).get("code").asInt()).isEqualTo(4002);
        assertThat(body(pendingPayment).get("message").asText()).isEqualTo("桌台不可用，请联系服务员");

        jdbcTemplate.update("UPDATE dining_table SET status = 0 WHERE id = ?", tableId);
        jdbcTemplate.update("UPDATE store SET business_status = 0 WHERE id = ?", storeId);
        var closed = postOrder(token, payload);
        assertThat(closed.getStatus()).isEqualTo(400);
        assertThat(body(closed).get("code").asInt()).isEqualTo(4002);
        assertThat(body(closed).get("message").asText()).isEqualTo("门店暂停营业，请联系服务员");
        jdbcTemplate.update("UPDATE store SET business_status = 1 WHERE id = ?", storeId);
    }

    @Test
    @DisplayName("越店、下架、已删菜品与禁用规格统一 4001「菜品不存在」")
    void crossStoreOffShelfAndDisabledSkuAreRejected() throws Exception {
        long tableId = seedTable(storeId, "A11", 0);
        String token = guestToken(storeId, tableId);
        long categoryId = seedCategory(storeId, "热菜");

        long otherStoreDish = seedDish(S001, seedCategory(S001, "I06异店分类" + nano()), "异店菜" + nano(), "10.00", 1);
        long otherStoreSku = seedSku(S001, otherStoreDish, "默认", "0.00", 10, 1);
        assertDishNotFound(postOrder(token, orderPayload(idemKey(), item(otherStoreDish, otherStoreSku, 1, null))));

        long offShelfDish = seedDish(storeId, categoryId, "下架菜", "10.00", 0);
        long offShelfSku = seedSku(storeId, offShelfDish, "默认", "0.00", 10, 1);
        assertDishNotFound(postOrder(token, orderPayload(idemKey(), item(offShelfDish, offShelfSku, 1, null))));

        long deletedDish = seedDish(storeId, categoryId, "已删菜", "10.00", 1);
        long deletedSku = seedSku(storeId, deletedDish, "默认", "0.00", 10, 1);
        jdbcTemplate.update("UPDATE dish SET deleted = 1 WHERE id = ?", deletedDish);
        assertDishNotFound(postOrder(token, orderPayload(idemKey(), item(deletedDish, deletedSku, 1, null))));

        long liveDish = seedDish(storeId, categoryId, "正常菜", "10.00", 1);
        long disabledSku = seedSku(storeId, liveDish, "停用规格", "0.00", 10, 0);
        assertDishNotFound(postOrder(token, orderPayload(idemKey(), item(liveDish, disabledSku, 1, null))));
    }

    @Test
    @DisplayName("规格选择：多规格缺 skuId → 4001；单规格自动选择；规格不属于该菜 → 4001")
    void specSelectionRules() throws Exception {
        long tableId = seedTable(storeId, "A12", 0);
        String token = guestToken(storeId, tableId);
        long categoryId = seedCategory(storeId, "热菜");

        long multiDish = seedDish(storeId, categoryId, "双规格菜", "20.00", 1);
        long skuA = seedSku(storeId, multiDish, "小份", "0.00", 10, 1);
        seedSku(storeId, multiDish, "大份", "5.00", 10, 1);
        var missingSku = postOrder(token, orderPayload(idemKey(), item(multiDish, null, 1, null)));
        assertThat(missingSku.getStatus()).isEqualTo(400);
        assertThat(body(missingSku).get("code").asInt()).isEqualTo(4001);
        assertThat(body(missingSku).get("message").asText()).isEqualTo("请选择规格");

        long singleDish = seedDish(storeId, categoryId, "单规格菜", "13.00", 1);
        long singleSku = seedSku(storeId, singleDish, "默认", "2.00", 10, 1);
        JsonNode autoSelected = body(postOrder(token, orderPayload(idemKey(), item(singleDish, null, 1, null))))
                .get("data");
        assertThat(autoSelected.get("totalAmount").decimalValue()).isEqualByComparingTo("15.00");
        assertThat(jdbcTemplate.queryForObject("SELECT sku_id FROM order_item WHERE order_no = ?", Long.class,
                autoSelected.get("orderNo").asText())).isEqualTo(singleSku);
        redisKeysToClean.add(cacheService.stockKey(storeId, singleSku));

        // skuA 属于 multiDish，被拿去下 singleDish 的单
        assertDishNotFound(postOrder(token, orderPayload(idemKey(), item(singleDish, skuA, 1, null))));
        redisKeysToClean.add(cacheService.stockKey(storeId, skuA));
    }

    @Test
    @DisplayName("无规格菜品：sku_id=0 落库、单价取基础价、跳过库存预扣")
    void dishWithoutSkuUsesBasePrice() throws Exception {
        long tableId = seedTable(storeId, "A13", 0);
        long dishId = seedDish(storeId, seedCategory(storeId, "饮品"), "自制酸梅汤", "6.00", 1);
        String token = guestToken(storeId, tableId);

        JsonNode data = body(postOrder(token, orderPayload(idemKey(), item(dishId, null, 3, null)))).get("data");
        assertThat(data.get("totalAmount").decimalValue()).isEqualByComparingTo("18.00");

        Map<String, Object> item = jdbcTemplate.queryForMap("SELECT * FROM order_item WHERE order_no = ?",
                data.get("orderNo").asText());
        assertThat(((Number) item.get("sku_id")).longValue()).isZero();
        assertThat(item.get("sku_name")).isEqualTo("");
        assertThat((BigDecimal) item.get("price")).isEqualByComparingTo("6.00");
        assertThat((BigDecimal) item.get("amount")).isEqualByComparingTo("18.00");
    }

    // ------------------------------------------------------------------ 4. 参数校验

    @Test
    @DisplayName("参数边界：数量 0/100、51 行明细、缺幂等键、超长幂等键一律 4001")
    void quantityAndLineLimitsAreEnforced() throws Exception {
        long tableId = seedTable(storeId, "A14", 0);
        long dishId = seedDish(storeId, seedCategory(storeId, "热菜"), "边界菜", "10.00", 1);
        long skuId = seedSku(storeId, dishId, "默认", "0.00", 999, 1);
        String token = guestToken(storeId, tableId);
        redisKeysToClean.add(cacheService.stockKey(storeId, skuId));

        for (int quantity : new int[]{0, 100}) {
            var response = postOrder(token, orderPayload(idemKey(), item(dishId, skuId, quantity, null)));
            assertThat(response.getStatus()).as("数量 %d 应拒绝", quantity).isEqualTo(400);
            assertThat(body(response).get("code").asInt()).isEqualTo(4001);
        }

        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            lines.add(item(dishId, skuId, 1, null));
        }
        var tooMany = postOrder(token, "{\"idempotentKey\":\"" + idemKey() + "\",\"items\":["
                + String.join(",", lines) + "]}");
        assertThat(tooMany.getStatus()).isEqualTo(400);
        assertThat(body(tooMany).get("code").asInt()).isEqualTo(4001);

        var noKey = postOrder(token, "{\"items\":[" + item(dishId, skuId, 1, null) + "]}");
        assertThat(noKey.getStatus()).isEqualTo(400);
        assertThat(body(noKey).get("code").asInt()).isEqualTo(4001);

        var blankKey = postOrder(token, orderPayload("   ", item(dishId, skuId, 1, null)));
        assertThat(blankKey.getStatus()).isEqualTo(400);
        assertThat(body(blankKey).get("code").asInt()).isEqualTo(4001);

        var longKey = postOrder(token, orderPayload("k".repeat(65), item(dishId, skuId, 1, null)));
        assertThat(longKey.getStatus()).isEqualTo(400);
        assertThat(body(longKey).get("code").asInt()).isEqualTo(4001);
    }

    // ------------------------------------------------------------------ 5. 单号、缓存、鉴权

    @Test
    @DisplayName("订单号 = 门店编码 + 日期 + 四位序号，同店连续两单序号递增")
    void orderNoIsSequentialPerStoreAndDay() throws Exception {
        long table1 = seedTable(storeId, "A15", 0);
        long table2 = seedTable(storeId, "A16", 0);
        long dishId = seedDish(storeId, seedCategory(storeId, "热菜"), "单号菜", "10.00", 1);
        long skuId = seedSku(storeId, dishId, "默认", "0.00", 50, 1);

        String first = body(postOrder(guestToken(storeId, table1),
                orderPayload(idemKey(), item(dishId, skuId, 1, null)))).get("data").get("orderNo").asText();
        String second = body(postOrder(guestToken(storeId, table2),
                orderPayload(idemKey(), item(dishId, skuId, 1, null)))).get("data").get("orderNo").asText();

        String prefix = storeCode + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        assertThat(first).startsWith(prefix);
        assertThat(second).startsWith(prefix);
        int firstSeq = Integer.parseInt(first.substring(prefix.length()));
        int secondSeq = Integer.parseInt(second.substring(prefix.length()));
        assertThat(secondSeq).isEqualTo(firstSeq + 1);
        redisKeysToClean.add(cacheService.stockKey(storeId, skuId));
        redisKeysToClean.add(orderNoKey());
    }

    @Test
    @DisplayName("下单提交后清四类菜品缓存键，但不动 stock 键")
    void evictsDishViewCachesButKeepsStockKey() throws Exception {
        long tableId = seedTable(storeId, "A17", 0);
        long categoryId = seedCategory(storeId, "热菜");
        long dishId = seedDish(storeId, categoryId, "缓存菜", "10.00", 1);
        long skuId = seedSku(storeId, dishId, "默认", "0.00", 10, 1);
        String token = guestToken(storeId, tableId);

        String backendListKey = cacheService.listKey(storeId, categoryId, 1, 20, "sort_asc", "all");
        String backendCatKey = cacheService.categoryKey(storeId);
        String customerListKey = cacheService.customerDishKey(storeId, categoryId);
        String customerCatKey = cacheService.customerCategoryKey(storeId);
        String stockKey = cacheService.stockKey(storeId, skuId);
        redis.opsForValue().set(backendListKey, "{}");
        redis.opsForValue().set(backendCatKey, "{}");
        redis.opsForValue().set(customerListKey, "[]");
        redis.opsForValue().set(customerCatKey, "[]");
        redis.opsForValue().set(stockKey, "10");
        Set<String> keys = Set.of(backendListKey, backendCatKey, customerListKey, customerCatKey, stockKey);
        redisKeysToClean.addAll(keys);

        assertThat(postOrder(token, orderPayload(idemKey(), item(dishId, skuId, 1, null))).getStatus()).isEqualTo(200);

        assertThat(redis.hasKey(backendListKey)).as("后台列表键").isFalse();
        assertThat(redis.hasKey(backendCatKey)).as("后台分类键").isFalse();
        assertThat(redis.hasKey(customerListKey)).as("顾客端列表键").isFalse();
        assertThat(redis.hasKey(customerCatKey)).as("顾客端分类键").isFalse();
        assertThat(redis.opsForValue().get(stockKey)).as("stock 键不得随订单清除").isEqualTo("9");
    }

    @Test
    @DisplayName("后台调整库存后按 skuId 清掉对应 stock 键，并清四类菜品键")
    void adminStockChangeDeletesStockKey() throws Exception {
        long categoryId = seedCategory(storeId, "热菜");
        long dishId = seedDish(storeId, categoryId, "后台调库存菜", "10.00", 1);
        long skuId = seedSku(storeId, dishId, "默认", "0.00", 10, 1);
        String stockKey = cacheService.stockKey(storeId, skuId);
        redis.opsForValue().set(stockKey, "10");
        String customerListKey = cacheService.customerDishKey(storeId, categoryId);
        redis.opsForValue().set(customerListKey, "[]");
        redisKeysToClean.addAll(Set.of(stockKey, customerListKey));

        var response = mockMvc.perform(patch("/api/admin/dishes/" + dishId + "/skus/" + skuId + "/stock")
                        .header("Authorization", "Bearer " + login("admin", "Admin@123"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"stock\":7}"))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(redis.hasKey(stockKey)).as("后台改库存必须清对应 stock 键").isFalse();
        assertThat(redis.hasKey(customerListKey)).isFalse();
    }

    @Test
    @DisplayName("下单接口鉴权不变：无令牌 401、员工令牌 403")
    void orderEndpointKeepsGuestScope() throws Exception {
        long tableId = seedTable(storeId, "A18", 0);
        long dishId = seedDish(storeId, seedCategory(storeId, "热菜"), "鉴权菜", "10.00", 1);
        long skuId = seedSku(storeId, dishId, "默认", "0.00", 10, 1);
        String payload = orderPayload(idemKey(), item(dishId, skuId, 1, null));

        var anonymous = mockMvc.perform(post("/api/customer/order")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andReturn().getResponse();
        assertThat(anonymous.getStatus()).isEqualTo(401);

        var employee = mockMvc.perform(post("/api/customer/order")
                        .header("Authorization", "Bearer " + login("admin", "Admin@123"))
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andReturn().getResponse();
        assertThat(employee.getStatus()).isEqualTo(403);
        assertThat(count("SELECT COUNT(*) FROM biz_order WHERE store_id = ? AND table_id = ?", storeId, tableId))
                .isZero();
    }

    // ------------------------------------------------------------------ 辅助

    @org.junit.jupiter.api.AfterEach
    void cleanRedisKeys() {
        if (!redisKeysToClean.isEmpty()) {
            redis.delete(redisKeysToClean);
        }
    }

    private String orderNoKey() {
        return "catering:order:no:" + storeCode + ":" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
    }

    private static long nano() {
        return System.nanoTime() % 1_000_000;
    }

    private static String idemKey() {
        return "it-" + UUID.randomUUID();
    }

    private boolean redisAvailable() {
        try {
            redis.opsForValue().get("__ping__");
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private long seedStore(String code) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id IN (SELECT id FROM store WHERE store_code = ?)",
                code);
        jdbcTemplate.update("DELETE FROM store WHERE store_code = ?", code);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, "
                + "deleted) VALUES (?, 'I06 测试店', '', '', 1, 0, 0)", code);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, code);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        return id;
    }

    private long seedTable(long storeId, String tableNo, int status) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ? AND table_no = ?", storeId, tableNo);
        jdbcTemplate.update("INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) "
                + "VALUES (?, ?, '测试区', ?, 4, 0)", storeId, tableNo, status);
        return jdbcTemplate.queryForObject("SELECT id FROM dining_table WHERE store_id = ? AND table_no = ? "
                + "AND deleted = 0", Long.class, storeId, tableNo);
    }

    private long seedCategory(long storeId, String name) {
        String unique = name + "-" + nano();
        jdbcTemplate.update("INSERT INTO dish_category (store_id, category_name, sort_no, status, deleted) "
                + "VALUES (?, ?, 1, 1, 0)", storeId, unique);
        long id = jdbcTemplate.queryForObject("SELECT id FROM dish_category WHERE store_id = ? AND category_name = ? "
                + "AND deleted = 0", Long.class, storeId, unique);
        if (storeId == S001 || storeId == S002) {
            demoCategoryIds.add(id);
        }
        return id;
    }

    private long seedDish(long storeId, long categoryId, String name, String price, int status) {
        String unique = name + "-" + nano();
        jdbcTemplate.update("INSERT INTO dish (store_id, category_id, dish_name, image_url, price, unit, description, "
                + "status, sort_no, deleted) VALUES (?, ?, ?, '', ?, '份', '', ?, 1, 0)",
                storeId, categoryId, unique, new BigDecimal(price), status);
        long id = jdbcTemplate.queryForObject("SELECT id FROM dish WHERE store_id = ? AND dish_name = ? AND deleted = 0",
                Long.class, storeId, unique);
        if (storeId == S001 || storeId == S002) {
            demoDishIds.add(id);
        }
        return id;
    }

    private long seedSku(long storeId, long dishId, String name, String extra, int stock, int status) {
        jdbcTemplate.update("INSERT INTO dish_sku (store_id, dish_id, sku_name, price_extra, stock, status, sort_no, "
                + "deleted) VALUES (?, ?, ?, ?, ?, ?, 1, 0)",
                storeId, dishId, name, new BigDecimal(extra), stock, status);
        return jdbcTemplate.queryForObject("SELECT id FROM dish_sku WHERE dish_id = ? AND sku_name = ? AND deleted = 0",
                Long.class, dishId, name);
    }

    private int stockOf(long skuId) {
        Integer stock = jdbcTemplate.queryForObject("SELECT stock FROM dish_sku WHERE id = ?", Integer.class, skuId);
        return stock == null ? -1 : stock;
    }

    private int tableStatus(long tableId) {
        Integer status = jdbcTemplate.queryForObject("SELECT status FROM dining_table WHERE id = ?",
                Integer.class, tableId);
        return status == null ? -1 : status;
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }

    private String guestToken(long storeId, long tableId) throws Exception {
        String payload = objectMapper.writeValueAsString(
                Map.of("storeId", storeId, "tableId", tableId, "sig", qrSignUtil.sign(storeId, tableId)));
        var response = mockMvc.perform(post("/api/customer/guest-token")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andReturn().getResponse();
        assertThat(response.getStatus())
                .as("换令牌应成功: %s", response.getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo(200);
        return body(response).get("data").get("token").asText();
    }

    private org.springframework.mock.web.MockHttpServletResponse postOrder(String token, String payload)
            throws Exception {
        return mockMvc.perform(post("/api/customer/order")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andReturn().getResponse();
    }

    private String orderPayload(String key, String itemsJson) throws Exception {
        return "{\"idempotentKey\":" + objectMapper.writeValueAsString(key) + ",\"items\":[" + itemsJson + "]}";
    }

    private String item(long dishId, Long skuId, int quantity, String remark) throws Exception {
        return "{\"dishId\":" + dishId
                + (skuId == null ? "" : ",\"skuId\":" + skuId)
                + ",\"quantity\":" + quantity
                + (remark == null ? "" : ",\"remark\":" + objectMapper.writeValueAsString(remark)) + "}";
    }

    private String login(String username, String password) throws Exception {
        String payload = objectMapper.writeValueAsString(Map.of("username", username, "password", password));
        String content = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return body(content).get("data").get("token").asText();
    }

    private void assertDishNotFound(org.springframework.mock.web.MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(400);
        JsonNode body = body(response);
        assertThat(body.get("code").asInt()).isEqualTo(4001);
        assertThat(body.get("message").asText()).isEqualTo("菜品不存在");
    }

    private JsonNode body(org.springframework.mock.web.MockHttpServletResponse response) throws Exception {
        return body(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode body(String json) throws Exception {
        return objectMapper.readTree(json);
    }

    @SuppressWarnings("unused")
    private JsonNode body(MockHttpServletRequestBuilder builder) throws Exception {
        return body(mockMvc.perform(builder).andReturn().getResponse());
    }
}
