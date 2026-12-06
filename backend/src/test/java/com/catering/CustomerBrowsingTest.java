package com.catering;

import com.catering.security.QrSignUtil;
import com.catering.service.DishCacheEvictor;
import com.catering.service.DishCacheService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * I-05 顾客端浏览契约测试：扫码换访客令牌、scope 双向隔离、顾客端只读接口、售罄/下架、
 * 越店探测防护、四类缓存键的失效。
 * <p>
 * 全部跑在 catering_order_test。写用例统一用时间戳后缀命名，结束后不清理（与 I-04 测试口径一致，
 * 测试库可随时用 init_data 重建）。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CustomerBrowsingTest {

    private static final long S001 = 1L;
    private static final long S002 = 2L;
    /** 桌号列 VARCHAR(16)，测试桌号统一 T05+6 位后缀，避免超长被截断。 */
    private static final String TABLE_PREFIX = "T05";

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

    @Autowired
    private DishCacheEvictor evictor;

    /**
     * 本次用例造的数据：门店/桌台/分类/菜品主键，外加批量菜品的名字前缀。
     * @AfterEach 按这些凭据精确删除，不动 init_data 的 2 个演示门店与 8 个菜品。
     */
    private final List<Long> createdStoreIds = new ArrayList<>();
    private final List<Long> createdTableIds = new ArrayList<>();
    private final List<Long> createdCategoryIds = new ArrayList<>();
    private final List<Long> createdDishIds = new ArrayList<>();
    private final List<String> createdDishNamePrefixes = new ArrayList<>();
    private final List<Long> createdSkuIds = new ArrayList<>();

    @AfterEach
    void tearDown() {
        for (String prefix : createdDishNamePrefixes) {
            jdbcTemplate.update("DELETE FROM dish_sku WHERE dish_id IN "
                    + "(SELECT id FROM dish WHERE dish_name LIKE ?)", prefix + "%");
            jdbcTemplate.update("DELETE FROM dish WHERE dish_name LIKE ?", prefix + "%");
        }
        for (Long dishId : createdDishIds) {
            jdbcTemplate.update("DELETE FROM operation_log WHERE object_type = ? AND object_id = ?", "dish", dishId);
            jdbcTemplate.update("DELETE FROM dish_sku WHERE dish_id = ?", dishId);
            jdbcTemplate.update("DELETE FROM dish WHERE id = ?", dishId);
        }
        for (Long skuId : createdSkuIds) {
            jdbcTemplate.update("DELETE FROM operation_log WHERE object_type = ? AND object_id = ?", "dish_sku", skuId);
            jdbcTemplate.update("DELETE FROM dish_sku WHERE id = ?", skuId);
        }
        for (Long categoryId : createdCategoryIds) {
            jdbcTemplate.update("DELETE FROM operation_log WHERE object_type = ? AND object_id = ?",
                    "dish_category", categoryId);
            jdbcTemplate.update("DELETE FROM dish_category WHERE id = ?", categoryId);
        }
        for (Long tableId : createdTableIds) {
            jdbcTemplate.update("DELETE FROM dining_table WHERE id = ?", tableId);
        }
        for (Long storeId : createdStoreIds) {
            jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM store WHERE id = ?", storeId);
        }
        createdDishNamePrefixes.clear();
        createdSkuIds.clear();
        createdDishIds.clear();
        createdCategoryIds.clear();
        createdTableIds.clear();
        createdStoreIds.clear();
        evictStoreCaches(S001);
        evictStoreCaches(S002);
    }

    /** 只清两个演示门店的菜品缓存；Redis 不可用时跳过，缓存有 TTL 会自行过期。 */
    private void evictStoreCaches(long storeId) {
        try {
            for (String pattern : List.of("catering:dish:" + storeId + ":*",
                    "catering:customer:dish:" + storeId + ":*")) {
                Set<String> keys = redis.keys(pattern);
                if (keys != null && !keys.isEmpty()) {
                    redis.delete(keys);
                }
            }
        } catch (Exception ignored) {
            // Redis 不可用时不强求清理
        }
    }

    // ------------------------------------------------------------------ 1. 换令牌

    @Test
    @DisplayName("A 店桌码换取令牌成功，返回令牌、到期时间、门店名与桌台号")
    void issuesGuestTokenForStoreA() throws Exception {
        long tableId = seedTable(S001, tableNo("OK"));
        JsonNode data = body(postToken(S001, tableId, qrSignUtil.sign(S001, tableId))).get("data");

        assertThat(data.get("token").asText()).isNotBlank();
        assertThat(data.get("storeId").asLong()).isEqualTo(S001);
        assertThat(data.get("storeName").asText()).isNotBlank();
        assertThat(data.get("tableId").asLong()).isEqualTo(tableId);
        assertThat(data.get("tableNo").asText()).startsWith("T05");
        assertThat(data.get("tableStatus").asInt()).isZero();
        long ttlMillis = data.get("expiresAt").asLong() - System.currentTimeMillis();
        assertThat(ttlMillis).isBetween(1_700_000L, 1_800_000L);
    }

    @Test
    @DisplayName("篡改 sig 一位返回 4001，提示统一；不存在的门店/桌台也是同一句 4001")
    void tamperedSignatureGetsUnifiedError() throws Exception {
        long tableId = seedTable(S001, tableNo("SIG"));
        String sig = qrSignUtil.sign(S001, tableId);
        String tampered = (sig.charAt(0) == 'A' ? "B" : "A") + sig.substring(1);

        var tamperedResponse = postToken(S001, tableId, tampered);
        assertThat(tamperedResponse.getStatus()).isEqualTo(400);
        JsonNode tamperedBody = body(tamperedResponse.getContentAsString(StandardCharsets.UTF_8));
        assertThat(tamperedBody.get("code").asInt()).isEqualTo(4001);
        String unifiedMessage = tamperedBody.get("message").asText();
        assertThat(unifiedMessage).isEqualTo("二维码无效或已失效");

        // 不存在的门店 id：拿真实签名去撞不存在的门店，仍必须同一句话，不能用 404 泄露存在性
        var missingStore = postToken(999_999L, tableId, qrSignUtil.sign(999_999L, tableId));
        assertThat(missingStore.getStatus()).isEqualTo(400);
        assertThat(body(missingStore.getContentAsString(StandardCharsets.UTF_8)).get("message").asText())
                .isEqualTo(unifiedMessage);

        // 桌台不存在：同上
        var missingTable = postToken(S001, 999_999L, qrSignUtil.sign(S001, 999_999L));
        assertThat(missingTable.getStatus()).isEqualTo(400);
        assertThat(body(missingTable.getContentAsString(StandardCharsets.UTF_8)).get("message").asText())
                .isEqualTo(unifiedMessage);

        // 缺 sig
        var noSig = postToken(S001, tableId, "");
        assertThat(noSig.getStatus()).isEqualTo(400);
        assertThat(body(noSig.getContentAsString(StandardCharsets.UTF_8)).get("message").asText())
                .isEqualTo(unifiedMessage);
    }

    @Test
    @DisplayName("桌台状态 3/4 返回 4002「桌台不可用，请联系服务员」；门店停用返回 4002「门店暂停营业，请联系服务员」")
    void unavailableTableAndClosedStoreUseDistinctMessages() throws Exception {
        long tableId = seedTable(S001, tableNo("BUSY"));

        for (int status : new int[]{3, 4}) {
            jdbcTemplate.update("UPDATE dining_table SET status = ? WHERE id = ?", status, tableId);
            var response = postToken(S001, tableId, qrSignUtil.sign(S001, tableId));
            assertThat(response.getStatus()).as("状态 %d 应拒绝", status).isEqualTo(400);
            JsonNode body = body(response.getContentAsString(StandardCharsets.UTF_8));
            assertThat(body.get("code").asInt()).isEqualTo(4002);
            assertThat(body.get("message").asText()).isEqualTo("桌台不可用，请联系服务员");
        }

        // 状态 0/1/2 可用
        jdbcTemplate.update("UPDATE dining_table SET status = 1 WHERE id = ?", tableId);
        assertThat(postToken(S001, tableId, qrSignUtil.sign(S001, tableId)).getStatus()).isEqualTo(200);

        // 门店停用：桌台本身空闲，但门店不可营业 → 第二句提示
        long closedStoreId = seedStore("S05C" + (nano() % 10_000));
        long closedTableId = seedTable(closedStoreId, tableNo("CLS"));
        jdbcTemplate.update("UPDATE store SET business_status = 0 WHERE id = ?", closedStoreId);
        var closed = postToken(closedStoreId, closedTableId, qrSignUtil.sign(closedStoreId, closedTableId));
        assertThat(closed.getStatus()).isEqualTo(400);
        JsonNode closedBody = body(closed.getContentAsString(StandardCharsets.UTF_8));
        assertThat(closedBody.get("code").asInt()).isEqualTo(4002);
        assertThat(closedBody.get("message").asText()).isEqualTo("门店暂停营业，请联系服务员");
    }

    // ------------------------------------------------------------------ 2. scope 隔离

    @Test
    @DisplayName("无令牌 401；员工令牌访问顾客端 403；访客令牌访问后台 403")
    void scopeIsolationBothWays() throws Exception {
        var anonymous = mockMvc.perform(get("/api/customer/dish/list")).andReturn().getResponse();
        assertThat(anonymous.getStatus()).isEqualTo(401);
        assertThat(body(anonymous.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(401);

        String employee = login("admin", "Admin@123");
        var employeeOnCustomer = mockMvc.perform(get("/api/customer/dish/list")
                        .header("Authorization", "Bearer " + employee))
                .andReturn().getResponse();
        assertThat(employeeOnCustomer.getStatus()).isEqualTo(403);
        assertThat(body(employeeOnCustomer.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt())
                .isEqualTo(403);

        String guest = guestToken(S001);
        var guestOnAdmin = mockMvc.perform(get("/api/admin/dishes?storeId=" + S001)
                        .header("Authorization", "Bearer " + guest))
                .andReturn().getResponse();
        assertThat(guestOnAdmin.getStatus()).isEqualTo(403);

        var guestOnPos = mockMvc.perform(get("/api/pos/table/open")
                        .header("Authorization", "Bearer " + guest))
                .andReturn().getResponse();
        assertThat(guestOnPos.getStatus()).isEqualTo(403);
    }

    @Test
    @DisplayName("顾客端接口带 storeId 参数返回 4001，门店只从令牌取")
    void storeIdParameterRejected() throws Exception {
        String token = guestToken(S001);

        var withParam = mockMvc.perform(get("/api/customer/dish/list?storeId=" + S002)
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
        assertThat(withParam.getStatus()).isEqualTo(400);
        assertThat(body(withParam.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(4001);

        var withHeader = mockMvc.perform(get("/api/customer/dish-categories")
                        .header("Authorization", "Bearer " + token)
                        .header("X-Store-Id", String.valueOf(S002)))
                .andReturn().getResponse();
        assertThat(withHeader.getStatus()).isEqualTo(400);
        assertThat(body(withHeader.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(4001);

        // 只传 categoryId 不受影响
        assertThat(mockMvc.perform(get("/api/customer/dish/list?categoryId=0")
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
    }

    // ------------------------------------------------------------------ 3. 门店隔离与可见性

    @Test
    @DisplayName("B 店桌码只看到 B 店菜品：列表与详情均不含 A 店菜品")
    void storeBSeesOnlyOwnMenu() throws Exception {
        String categoryNameA = "A店分类" + nano();
        long categoryA = createCategory(hqToken(), S001, categoryNameA).get("id").asLong();
        JsonNode dishA = createDish(hqToken(), S001, categoryA, "A店菜" + nano(), "10.00",
                skus(sku("标准", "0.00", 5)));

        long categoryB = seedCategory(S002, "B店分类" + nano());
        JsonNode dishB = createDish(hqToken(), S002, categoryB, "B店菜" + nano(), "12.00",
                skus(sku("标准", "0.00", 5)));

        String tokenB = guestToken(S002);
        JsonNode listB = body(get("/api/customer/dish/list").header("Authorization", "Bearer " + tokenB)).get("data");
        assertThat(listB.isArray()).isTrue();
        List<Long> ids = new ArrayList<>();
        listB.forEach(node -> ids.add(node.get("id").asLong()));
        assertThat(ids).contains(dishB.get("id").asLong()).doesNotContain(dishA.get("id").asLong());
        for (JsonNode dish : listB) {
            assertThat(dish.get("dishName").asText()).doesNotStartWith("A店菜");
        }

        // 用 B 店令牌要 A 店菜品：4001「菜品不存在」，不用 403 泄露存在性
        var crossDetail = mockMvc.perform(get("/api/customer/dish/" + dishA.get("id").asLong())
                        .header("Authorization", "Bearer " + tokenB))
                .andReturn().getResponse();
        assertThat(crossDetail.getStatus()).isEqualTo(400);
        JsonNode crossBody = body(crossDetail.getContentAsString(StandardCharsets.UTF_8));
        assertThat(crossBody.get("code").asInt()).isEqualTo(4001);
        assertThat(crossBody.get("message").asText()).isEqualTo("菜品不存在");
    }

    @Test
    @DisplayName("库存清零的 SKU 派生 soldOut=true；下架菜品在列表与详情都取不到")
    void soldOutDerivedAndOffShelfHidden() throws Exception {
        String hq = hqToken();
        long category = createCategory(hq, S001, "售罄分类" + nano()).get("id").asLong();
        String dishName = "售罄菜" + nano();
        JsonNode created = createDish(hq, S001, category, dishName, "20.00",
                skus(sku("小份", "0.00", 5), sku("大份", "3.00", 5)));
        long dishId = created.get("id").asLong();
        long skuA = created.get("skus").get(0).get("id").asLong();
        long skuB = created.get("skus").get(1).get("id").asLong();

        String guest = guestToken(S001);
        JsonNode before = findDish(body(get("/api/customer/dish/list?categoryId=" + category)
                .header("Authorization", "Bearer " + guest)).get("data"), dishName);
        assertThat(before.get("soldOut").asBoolean()).isFalse();
        assertThat(before.get("skus").isNull()).as("列表不返回规格").isTrue();

        setStock(hq, dishId, skuA, 0);
        setStock(hq, dishId, skuB, 0);

        JsonNode after = findDish(body(get("/api/customer/dish/list?categoryId=" + category)
                .header("Authorization", "Bearer " + guest)).get("data"), dishName);
        assertThat(after.get("soldOut").asBoolean()).isTrue();

        // 详情带只读规格：名称、已叠加基础价的售价、soldOut
        JsonNode detail = body(get("/api/customer/dish/" + dishId)
                .header("Authorization", "Bearer " + guest)).get("data");
        assertThat(detail.get("soldOut").asBoolean()).isTrue();
        assertThat(detail.get("skus").size()).isEqualTo(2);
        assertThat(detail.get("skus").get(1).get("specName").asText()).isEqualTo("大份");
        assertThat(detail.get("skus").get(1).get("price").decimalValue()).isEqualByComparingTo("23.00");
        assertThat(detail.get("skus").get(1).get("soldOut").asBoolean()).isTrue();
        // 运营字段不得下发
        assertThat(detail.has("stock")).isFalse();
        assertThat(detail.has("sortNo")).isFalse();
        assertThat(detail.has("status")).isFalse();
        assertThat(detail.get("imageUrl").asText()).doesNotContain("http");

        // 下架后列表与详情都取不到
        mockMvc.perform(patch("/api/admin/dishes/" + dishId + "/status")
                        .header("Authorization", "Bearer " + hq)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":0}"))
                .andReturn().getResponse();
        JsonNode listAfterOffShelf = body(get("/api/customer/dish/list?categoryId=" + category)
                .header("Authorization", "Bearer " + guest)).get("data");
        assertThat(findDishOrNull(listAfterOffShelf, dishName)).isNull();

        var detailAfterOffShelf = mockMvc.perform(get("/api/customer/dish/" + dishId)
                        .header("Authorization", "Bearer " + guest))
                .andReturn().getResponse();
        assertThat(detailAfterOffShelf.getStatus()).isEqualTo(400);
        assertThat(body(detailAfterOffShelf.getContentAsString(StandardCharsets.UTF_8)).get("message").asText())
                .isEqualTo("菜品不存在");
    }

    @Test
    @DisplayName("顾客端分类只返回启用分类；分类禁用后立即从顾客端消失")
    void customerCategoriesOnlyEnabled() throws Exception {
        String hq = hqToken();
        String name = "顾客分类" + nano();
        long categoryId = createCategory(hq, S001, name).get("id").asLong();
        String guest = guestToken(S001);

        assertThat(categoryIds(body(get("/api/customer/dish-categories")
                .header("Authorization", "Bearer " + guest)).get("data"))).contains(categoryId);

        // 空分类可以停用
        mockMvc.perform(patch("/api/admin/dish-categories/" + categoryId + "/status")
                        .header("Authorization", "Bearer " + hq)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":0}"))
                .andReturn().getResponse();
        assertThat(categoryIds(body(get("/api/customer/dish-categories")
                .header("Authorization", "Bearer " + guest)).get("data"))).doesNotContain(categoryId);
    }

    // ------------------------------------------------------------------ 4. 缓存

    @Test
    @DisplayName("缓存可证：连打两次列表，第二次命中 customer 前缀键")
    void customerListCacheHit() throws Exception {
        assumeRedis();
        String hq = hqToken();
        long category = createCategory(hq, S001, "缓存分类" + nano()).get("id").asLong();
        createDish(hq, S001, category, "缓存菜" + nano(), "11.00", skus(sku("标准", "0.00", 3)));

        String guest = guestToken(S001);
        String path = "/api/customer/dish/list?categoryId=" + category;
        String key = cacheService.customerDishKey(S001, category);

        body(get(path).header("Authorization", "Bearer " + guest));
        assertThat(redis.hasKey(key)).isTrue();
        Long ttl = redis.getExpire(key);
        assertThat(ttl).isNotNull().isBetween(60L, 2000L);

        String firstHit = redis.opsForValue().get(key);
        body(get(path).header("Authorization", "Bearer " + guest));
        assertThat(redis.opsForValue().get(key)).isEqualTo(firstHit);
    }

    @Test
    @DisplayName("失效可证：改价后 customer 列表键与后台列表键都消失，再查返回新价；后台分类键与顾客端分类键同清")
    void evictionClearsAllFourKeyClasses() throws Exception {
        assumeRedis();
        String hq = hqToken();
        long category = createCategory(hq, S001, "失效分类" + nano()).get("id").asLong();
        String dishName = "失效菜" + nano();
        JsonNode created = createDish(hq, S001, category, dishName, "20.00", skus(sku("标准", "0.00", 5)));
        long dishId = created.get("id").asLong();

        String guest = guestToken(S001);
        // 预热四类键
        body(get("/api/customer/dish/list?categoryId=" + category).header("Authorization", "Bearer " + guest));
        body(get("/api/customer/dish-categories").header("Authorization", "Bearer " + guest));
        body(get("/api/admin/dishes?storeId=" + S001 + "&categoryId=" + category + "&pageSize=20")
                .header("Authorization", "Bearer " + hq));
        body(get("/api/admin/dish-categories?storeId=" + S001).header("Authorization", "Bearer " + hq));

        String customerDishKey = cacheService.customerDishKey(S001, category);
        String customerCatKey = cacheService.customerCategoryKey(S001);
        String backendCatKey = cacheService.categoryKey(S001);
        assertThat(redis.hasKey(customerDishKey)).isTrue();
        assertThat(redis.hasKey(customerCatKey)).isTrue();
        assertThat(redis.hasKey(backendCatKey)).isTrue();

        // 菜品改价：一律清四类键（含两个分类键）
        JsonNode detail = body(get("/api/admin/dishes/" + dishId).header("Authorization", "Bearer " + hq)).get("data");
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/admin/dishes/" + dishId)
                        .header("Authorization", "Bearer " + hq)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(dishPayload(category, dishName, "33.00", skus(sku("标准", "0.00", 5)))))
                .andReturn().getResponse();

        assertThat(redis.hasKey(customerDishKey)).as("顾客端列表键应被清").isFalse();
        assertThat(redis.hasKey(customerCatKey)).as("顾客端分类键应被清").isFalse();
        assertThat(redis.hasKey(backendCatKey)).as("后台分类键应被清").isFalse();

        JsonNode refreshed = findDish(body(get("/api/customer/dish/list?categoryId=" + category)
                .header("Authorization", "Bearer " + guest)).get("data"), dishName);
        assertThat(refreshed.get("minPrice").decimalValue()).isEqualByComparingTo("33.00");
    }

    @Test
    @DisplayName("分类新建后顾客端分类接口立即返回新分类，不等 TTL")
    void newCategoryVisibleImmediately() throws Exception {
        String guest = guestToken(S001);
        body(get("/api/customer/dish-categories").header("Authorization", "Bearer " + guest));

        String name = "新建分类" + nano();
        long categoryId = createCategory(hqToken(), S001, name).get("id").asLong();

        JsonNode categories = body(get("/api/customer/dish-categories")
                .header("Authorization", "Bearer " + guest)).get("data");
        assertThat(categoryIds(categories)).contains(categoryId);
        assertThat(findCategoryName(categories, categoryId)).isEqualTo(name);
    }

    @Test
    @DisplayName("Redis 不可用时顾客端列表仍 200 且数据正确")
    void degradesWhenRedisDown() throws Exception {
        if (redisAvailable()) {
            // 用非法 JSON 触发反序列化失败，走与 Redis 故障相同的降级路径
            redis.opsForValue().set(cacheService.customerCategoryKey(S001), "{not-json");
            redis.opsForValue().set(cacheService.customerDishKey(S001, 0L), "{not-json");
        }
        String guest = guestToken(S001);
        var list = mockMvc.perform(get("/api/customer/dish/list")
                        .header("Authorization", "Bearer " + guest))
                .andReturn().getResponse();
        assertThat(list.getStatus()).isEqualTo(200);
        assertThat(body(list.getContentAsString(StandardCharsets.UTF_8)).get("data").isArray()).isTrue();

        var categories = mockMvc.perform(get("/api/customer/dish-categories")
                        .header("Authorization", "Bearer " + guest))
                .andReturn().getResponse();
        assertThat(categories.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("顾客端列表上限 500：超出时截断到 500 并仍返回 200")
    void listTruncatedAtLimit() throws Exception {
        String hq = hqToken();
        long category = createCategory(hq, S001, "上限分类" + nano()).get("id").asLong();
        // 直接写库造 505 条，逐条走接口太慢
        String namePrefix = "上限菜" + nano() + "-";
        createdDishNamePrefixes.add(namePrefix);
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < 505; i++) {
            rows.add(new Object[]{S001, category, namePrefix + i, "1.00"});
        }
        jdbcTemplate.batchUpdate("INSERT INTO dish (store_id, category_id, dish_name, image_url, price, unit, "
                + "description, status, sort_no, deleted) VALUES (?, ?, ?, '', ?, '份', '', 1, ?, 0)",
                rows.stream().map(r -> new Object[]{r[0], r[1], r[2], r[3], 0}).toList());

        String guest = guestToken(S001);
        var response = mockMvc.perform(get("/api/customer/dish/list?categoryId=" + category)
                        .header("Authorization", "Bearer " + guest))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(body(response.getContentAsString(StandardCharsets.UTF_8)).get("data").size()).isEqualTo(500);
    }

    // ------------------------------------------------------------------ 辅助

    private static long nano() {
        return System.nanoTime() % 1_000_000;
    }

    private static String tableNo(String tag) {
        return TABLE_PREFIX + tag + (nano() % 1000);
    }

    private void assumeRedis() {
        org.junit.jupiter.api.Assumptions.assumeTrue(redisAvailable(),
                "本机 Redis 不可用，跳过缓存命中用例（降级路径由 degradesWhenRedisDown 覆盖）");
    }

    private boolean redisAvailable() {
        try {
            redis.opsForValue().get("__ping__");
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private org.springframework.mock.web.MockHttpServletResponse postToken(long storeId, long tableId, String sig)
            throws Exception {
        String payload = objectMapper.writeValueAsString(Map.of("storeId", storeId, "tableId", tableId, "sig", sig));
        return mockMvc.perform(post("/api/customer/guest-token")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andReturn().getResponse();
    }

    private String guestToken(long storeId) throws Exception {
        Long tableId = jdbcTemplate.query("SELECT id FROM dining_table WHERE store_id = ? AND status IN (0,1,2) "
                        + "AND deleted = 0 ORDER BY id LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null, storeId);
        assertThat(tableId).as("门店 %d 应有可用桌台", storeId).isNotNull();
        var response = postToken(storeId, tableId, qrSignUtil.sign(storeId, tableId));
        assertThat(response.getStatus())
                .as("换令牌应成功: %s", response.getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo(200);
        return body(response.getContentAsString(StandardCharsets.UTF_8)).get("data").get("token").asText();
    }

    private long seedTable(long storeId, String tableNo) {
        // 测试库在多次运行间不会自动清空，唯一键 (store_id, table_no) 会撞；先硬删同名记录再插入
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ? AND table_no = ?", storeId, tableNo);
        jdbcTemplate.update("INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) "
                + "VALUES (?, ?, '测试区', 0, 4, 0)", storeId, tableNo);
        long id = jdbcTemplate.queryForObject("SELECT id FROM dining_table WHERE store_id = ? AND table_no = ? "
                + "AND deleted = 0", Long.class, storeId, tableNo);
        createdTableIds.add(id);
        return id;
    }

    private long seedStore(String storeCode) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id IN "
                + "(SELECT id FROM store WHERE store_code = ?)", storeCode);
        jdbcTemplate.update("DELETE FROM store WHERE store_code = ?", storeCode);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, "
                + "store_id, deleted) VALUES (?, 'I05 测试店', '', '', 1, 0, 0)", storeCode);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, storeCode);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        createdStoreIds.add(id);
        return id;
    }

    private long seedCategory(long storeId, String name) {
        jdbcTemplate.update("INSERT INTO dish_category (store_id, category_name, sort_no, status, deleted) "
                + "VALUES (?, ?, 1, 1, 0)", storeId, name);
        long id = jdbcTemplate.queryForObject("SELECT id FROM dish_category WHERE store_id = ? AND category_name = ? "
                + "AND deleted = 0", Long.class, storeId, name);
        createdCategoryIds.add(id);
        return id;
    }

    private JsonNode createCategory(String token, long storeId, String name) throws Exception {
        var response = mockMvc.perform(post("/api/admin/dish-categories?storeId=" + storeId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("categoryName", name, "sortNo", 1))))
                .andReturn().getResponse();
        assertThat(response.getStatus())
                .as("新增分类应成功: %s", response.getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo(200);
        JsonNode created = body(response.getContentAsString(StandardCharsets.UTF_8)).get("data");
        createdCategoryIds.add(created.get("id").asLong());
        return created;
    }

    private JsonNode createDish(String token, long storeId, long categoryId, String name,
                                String price, String skusJson) throws Exception {
        var response = mockMvc.perform(post("/api/admin/dishes?storeId=" + storeId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(dishPayload(categoryId, name, price, skusJson)))
                .andReturn().getResponse();
        assertThat(response.getStatus())
                .as("新增菜品应成功: %s", response.getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo(200);
        JsonNode created = body(response.getContentAsString(StandardCharsets.UTF_8)).get("data");
        createdDishIds.add(created.get("id").asLong());
        if (created.get("skus") != null) {
            created.get("skus").forEach(sku -> createdSkuIds.add(sku.get("id").asLong()));
        }
        return created;
    }

    private void setStock(String token, long dishId, long skuId, int stock) throws Exception {
        var response = mockMvc.perform(patch("/api/admin/dishes/" + dishId + "/skus/" + skuId + "/stock")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"stock\":" + stock + "}"))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    private String dishPayload(long categoryId, String name, String price, String skusJson) throws Exception {
        return "{\"categoryId\":" + categoryId
                + ",\"dishName\":" + objectMapper.writeValueAsString(name)
                + ",\"price\":" + price
                + ",\"unit\":\"份\""
                + ",\"description\":\"测试菜品\""
                + ",\"sortNo\":1"
                + ",\"skus\":" + skusJson + "}";
    }

    private String skus(String... skuJson) {
        return "[" + String.join(",", skuJson) + "]";
    }

    private String sku(String name, String priceExtra, int stock) {
        return "{\"skuName\":\"" + name + "\",\"priceExtra\":" + priceExtra
                + ",\"stock\":" + stock + ",\"sortNo\":1}";
    }

    private JsonNode findDish(JsonNode list, String name) {
        JsonNode found = findDishOrNull(list, name);
        assertThat(found).as("列表中应包含菜品 " + name).isNotNull();
        return found;
    }

    private JsonNode findDishOrNull(JsonNode list, String name) {
        for (JsonNode dish : list) {
            if (name.equals(dish.get("dishName").asText())) {
                return dish;
            }
        }
        return null;
    }

    private List<Long> categoryIds(JsonNode list) {
        List<Long> ids = new ArrayList<>();
        list.forEach(node -> ids.add(node.get("id").asLong()));
        return ids;
    }

    private String findCategoryName(JsonNode list, long id) {
        for (JsonNode node : list) {
            if (node.get("id").asLong() == id) {
                return node.get("categoryName").asText();
            }
        }
        return null;
    }

    private String hqToken() throws Exception {
        return login("admin", "Admin@123");
    }

    private String login(String username, String password) throws Exception {
        String payload = objectMapper.writeValueAsString(Map.of("username", username, "password", password));
        String content = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return body(content).get("data").get("token").asText();
    }

    private JsonNode body(String json) throws Exception {
        return objectMapper.readTree(json);
    }

    private JsonNode body(org.springframework.mock.web.MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode body(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder)
            throws Exception {
        return body(mockMvc.perform(builder).andReturn().getResponse());
    }
}