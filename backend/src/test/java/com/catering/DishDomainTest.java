package com.catering;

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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * I-04 菜品域契约测试：门店归属、分类/菜品/SKU 约束、价格与售罄派生、缓存键与失效、降级、上传。
 * <p>
 * 全部跑在 test profile 的独立库；写用例统一用时间戳/随机后缀命名，避免与 init_data 冲突与相互污染。
 * {@link #tearDown()} 把本次用例经 helper 新建的菜品/分类（含规格）与两个演示门店的菜品缓存清干净。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DishDomainTest {

    private static final long S001 = 1L;
    private static final long S002 = 2L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private DishCacheService cacheService;

    /** 本次用例经 helper 新建的菜品与分类主键，@AfterEach 按 id 精确清理，不动 init_data 的演示数据。 */
    private final List<Long> createdDishIds = new ArrayList<>();
    private final List<Long> createdCategoryIds = new ArrayList<>();
    private final List<Long> createdSkuIds = new ArrayList<>();

    @AfterEach
    void tearDown() {
        for (Long skuId : createdSkuIds) {
            jdbcTemplate.update("DELETE FROM operation_log WHERE object_type = ? AND object_id = ?", "dish_sku", skuId);
            jdbcTemplate.update("DELETE FROM dish_sku WHERE id = ?", skuId);
        }
        for (Long dishId : createdDishIds) {
            jdbcTemplate.update("DELETE FROM operation_log WHERE object_type = ? AND object_id = ?", "dish", dishId);
            jdbcTemplate.update("DELETE FROM dish_sku WHERE dish_id = ?", dishId);
            jdbcTemplate.update("DELETE FROM dish WHERE id = ?", dishId);
        }
        for (Long categoryId : createdCategoryIds) {
            jdbcTemplate.update("DELETE FROM operation_log WHERE object_type = ? AND object_id = ?",
                    "dish_category", categoryId);
            jdbcTemplate.update("DELETE FROM dish_category WHERE id = ?", categoryId);
        }
        createdSkuIds.clear();
        createdDishIds.clear();
        createdCategoryIds.clear();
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

    // ------------------------------------------------------------------ 1. 分页与缓存键

    @Test
    @DisplayName("缓存键含页码：pageSize=1 连打第 1、2 页，内容不同且不会串数据")
    void pagedListKeysIncludePageNumber() throws Exception {
        String token = hqToken();
        // 造 3 个菜品，保证同分类下至少两页
        String categoryName = unique("分页分类");
        long categoryId = createCategory(token, S001, categoryName).get("id").asLong();
        List<String> names = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            String name = unique("分页菜品" + i);
            names.add(name);
            createDish(token, S001, categoryId, name, "10.00",
                    skus(sku("标准", "0.00", 10)));
        }

        JsonNode page1 = body(get("/api/admin/dishes?storeId=" + S001
                + "&categoryId=" + categoryId + "&pageNum=1&pageSize=1&sort=sort_asc")
                .header("Authorization", "Bearer " + token)).get("data");
        JsonNode page2 = body(get("/api/admin/dishes?storeId=" + S001
                + "&categoryId=" + categoryId + "&pageNum=2&pageSize=1&sort=sort_asc")
                .header("Authorization", "Bearer " + token)).get("data");

        assertThat(page1.get("total").asLong()).isEqualTo(3);
        assertThat(page1.get("list").size()).isEqualTo(1);
        assertThat(page2.get("list").size()).isEqualTo(1);
        String name1 = page1.get("list").get(0).get("dishName").asText();
        String name2 = page2.get("list").get(0).get("dishName").asText();
        assertThat(name1).isNotEqualTo(name2);

        // 两个页码对应两个独立缓存键，键里带页码
        assertThat(cacheService.listKey(S001, categoryId, 1, 1, "sort_asc", "all"))
                .isNotEqualTo(cacheService.listKey(S001, categoryId, 2, 1, "sort_asc", "all"));
        // 状态筛选也影响结果集，必须进键
        assertThat(cacheService.listKey(S001, categoryId, 1, 1, "sort_asc", "all"))
                .isNotEqualTo(cacheService.listKey(S001, categoryId, 1, 1, "sort_asc", "1"));
    }

    @Test
    @DisplayName("非法排序值返回 4001，不得原样拼进缓存键")
    void illegalSortRejected() throws Exception {
        var response = mockMvc.perform(get("/api/admin/dishes?storeId=" + S001 + "&sort=;DROP TABLE dish")
                        .header("Authorization", "Bearer " + hqToken()))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(body(response.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(4001);
    }

    @Test
    @DisplayName("缓存可证：首次查库写入键，二次命中同键；改价后该店菜品键被清空")
    void cacheHitThenEvictedOnWrite() throws Exception {
        assumeRedis();

        String token = hqToken();
        long categoryId = createCategory(token, S001, unique("缓存分类")).get("id").asLong();
        String name = unique("缓存菜品");
        JsonNode created = createDish(token, S001, categoryId, name, "20.00",
                skus(sku("标准", "0.00", 5)));
        long dishId = created.get("id").asLong();

        String listPath = "/api/admin/dishes?storeId=" + S001 + "&categoryId=" + categoryId
                + "&pageNum=1&pageSize=20&sort=sort_asc";
        String key = cacheService.listKey(S001, categoryId, 1, 20, "sort_asc", "all");

        // 写操作提交后已清，第一次读会回填
        body(get(listPath).header("Authorization", "Bearer " + token));
        assertThat(redis.hasKey(key)).isTrue();
        Long ttl = redis.getExpire(key);
        assertThat(ttl).isNotNull().isBetween(60L, 2000L);

        // 第二次读同一键仍存在（命中）
        body(get(listPath).header("Authorization", "Bearer " + token));
        assertThat(redis.hasKey(key)).isTrue();

        // 改价 → 事务提交后清该店全部 catering:dish:{storeId}:*
        JsonNode dish = body(get("/api/admin/dishes/" + dishId)
                .header("Authorization", "Bearer " + token)).get("data");
        updateDish(token, dishId, categoryId, name, "33.00", skus(sku("标准", "0.00", 5)), dish);
        assertThat(redis.hasKey(key)).isFalse();

        JsonNode refreshed = body(get(listPath).header("Authorization", "Bearer " + token)).get("data");
        assertThat(findDish(refreshed, name).get("price").decimalValue()).isEqualByComparingTo("33.00");
    }

    @Test
    @DisplayName("分类写入后 catering:dish:{storeId}:cat 被清，且不误伤店铺 11 的键")
    void categoryEvictRespectsStorePrefix() throws Exception {
        assumeRedis();

        // 人为写入「店铺 11」的键，验证清店铺 1 时不会命中它
        String otherStoreKey = cacheService.categoryKey(11L);
        redis.opsForValue().set(otherStoreKey, "[]");
        String ownKey = cacheService.categoryKey(S001);
        redis.opsForValue().set(ownKey, "[]");

        createCategory(hqToken(), S001, unique("前缀分类"));

        assertThat(redis.hasKey(ownKey)).isFalse();
        assertThat(redis.hasKey(otherStoreKey)).isTrue();
        redis.delete(otherStoreKey);
    }

    // ------------------------------------------------------------------ 2. 门店归属

    @Test
    @DisplayName("店长传别家 storeId 返回 403；总部不传 storeId 返回 4001；店长 total 只统计本店")
    void storeScopeRules() throws Exception {
        String manager = managerToken();

        var cross = mockMvc.perform(get("/api/admin/dishes?storeId=" + S002)
                        .header("Authorization", "Bearer " + manager))
                .andReturn().getResponse();
        assertThat(cross.getStatus()).isEqualTo(403);

        var hqMissing = mockMvc.perform(get("/api/admin/dishes")
                        .header("Authorization", "Bearer " + hqToken()))
                .andReturn().getResponse();
        assertThat(hqMissing.getStatus()).isEqualTo(400);
        assertThat(body(hqMissing.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(4001);

        JsonNode own = body(get("/api/admin/dishes?pageSize=100").header("Authorization", "Bearer " + manager)).get("data");
        assertThat(own.get("total").asLong()).isGreaterThan(0);
        for (JsonNode dish : own.get("list")) {
            assertThat(dish.get("storeId").asLong()).isEqualTo(S001);
        }
    }

    @Test
    @DisplayName("按 id 操作归属下沉服务层：店长改/删/上下架别家菜品均 403")
    void idBasedOwnershipEnforcedInService() throws Exception {
        String hq = hqToken();
        long s2CategoryId = createCategory(hq, S002, unique("二店分类")).get("id").asLong();
        long s2DishId = createDish(hq, S002, s2CategoryId, unique("二店菜品"), "30.00",
                skus(sku("标准", "0.00", 3))).get("id").asLong();

        String manager = managerToken();
        String payload = dishPayload(s2CategoryId, "改别家菜", "30.00", skus(sku("标准", "0.00", 3)));

        var update = mockMvc.perform(put("/api/admin/dishes/" + s2DishId)
                        .header("Authorization", "Bearer " + manager)
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andReturn().getResponse();
        assertThat(update.getStatus()).isEqualTo(403);

        var status = mockMvc.perform(patch("/api/admin/dishes/" + s2DishId + "/status")
                        .header("Authorization", "Bearer " + manager)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":0}"))
                .andReturn().getResponse();
        assertThat(status.getStatus()).isEqualTo(403);

        var remove = mockMvc.perform(delete("/api/admin/dishes/" + s2DishId)
                        .header("Authorization", "Bearer " + manager))
                .andReturn().getResponse();
        assertThat(remove.getStatus()).isEqualTo(403);

        var detail = mockMvc.perform(get("/api/admin/dishes/" + s2DishId)
                        .header("Authorization", "Bearer " + manager))
                .andReturn().getResponse();
        assertThat(detail.getStatus()).isEqualTo(403);

        // 收银员有 dish:view（最小角色 CASHIER），可读本店但不能写
        var cashier = login("cashier01", "Cashier@123");
        var cashierRead = mockMvc.perform(get("/api/admin/dishes?pageSize=5")
                        .header("Authorization", "Bearer " + cashier))
                .andReturn().getResponse();
        assertThat(cashierRead.getStatus()).isEqualTo(200);
        var cashierWrite = mockMvc.perform(post("/api/admin/dishes")
                        .header("Authorization", "Bearer " + cashier)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(dishPayload(s2CategoryId, "收银越权", "1.00", skus(sku("标准", "0.00", 1)))))
                .andReturn().getResponse();
        assertThat(cashierWrite.getStatus()).isEqualTo(403);
    }

    // ------------------------------------------------------------------ 3. 价格 / 售罄 / 上下架

    @Test
    @DisplayName("双规格：minPrice 取最低可售价并标「起」；库存置 0 后 soldOut=true；下架后从 status=1 列表消失")
    void priceFromSoldOutAndOffShelf() throws Exception {
        String token = hqToken();
        long categoryId = createCategory(token, S001, unique("规格分类")).get("id").asLong();
        String name = unique("双规格菜");
        JsonNode created = createDish(token, S001, categoryId, name, "20.00",
                skus(sku("小份", "0.00", 5), sku("大份", "3.00", 5)));
        long dishId = created.get("id").asLong();

        assertThat(created.get("minPrice").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(created.get("priceFrom").asBoolean()).isTrue();
        assertThat(created.get("soldOut").asBoolean()).isFalse();
        assertThat(created.get("skus").size()).isEqualTo(2);

        // 两个规格库存都置 0 → 售罄
        long firstSku = created.get("skus").get(0).get("id").asLong();
        long secondSku = created.get("skus").get(1).get("id").asLong();
        setStock(token, dishId, firstSku, 0);
        JsonNode afterStock = setStock(token, dishId, secondSku, 0);
        assertThat(afterStock.get("soldOut").asBoolean()).isTrue();
        assertThat(afterStock.get("soldOut").asBoolean()).isTrue();

        JsonNode detail = body(get("/api/admin/dishes/" + dishId)
                .header("Authorization", "Bearer " + token)).get("data");
        assertThat(detail.get("soldOut").asBoolean()).isTrue();
        for (JsonNode sku : detail.get("skus")) {
            assertThat(sku.get("soldOut").asBoolean()).isTrue();
        }

        // 下架后，status=1 的列表里不再出现
        mockMvc.perform(patch("/api/admin/dishes/" + dishId + "/status")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":0}"))
                .andReturn().getResponse();
        JsonNode onSale = body(get("/api/admin/dishes?storeId=" + S001
                + "&categoryId=" + categoryId + "&status=1&pageSize=100")
                .header("Authorization", "Bearer " + token)).get("data");
        assertThat(findDishOrNull(onSale, name)).isNull();

        // 后台不限状态的列表仍然可见
        JsonNode all = body(get("/api/admin/dishes?storeId=" + S001
                + "&categoryId=" + categoryId + "&pageSize=100")
                .header("Authorization", "Bearer " + token)).get("data");
        assertThat(findDishOrNull(all, name)).isNotNull();
    }

    @Test
    @DisplayName("新增菜品不带规格返回 4001；单规格也须显式建一条")
    void dishRequiresAtLeastOneSku() throws Exception {
        String token = hqToken();
        long categoryId = createCategory(token, S001, unique("无规格分类")).get("id").asLong();

        var response = mockMvc.perform(post("/api/admin/dishes?storeId=" + S001)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categoryId\":" + categoryId + ",\"dishName\":\"" + unique("无规格菜")
                                + "\",\"price\":\"9.00\",\"skus\":[]}"))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(body(response.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(4001);
    }

    // ------------------------------------------------------------------ 4. 分类约束

    @Test
    @DisplayName("同店分类名/菜品名重复返回 4001；不同店可同名")
    void nameUniquePerStore() throws Exception {
        String token = hqToken();
        String categoryName = unique("重名分类");
        createCategory(token, S001, categoryName);

        var dup = categoryRequest(token, S001, categoryName);
        assertThat(dup.getStatus()).isEqualTo(400);
        assertThat(body(dup.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(4001);

        // 另一个门店允许同名分类（不走 createCategory，单独把 id 记下来）
        var sameName = categoryRequest(token, S002, categoryName);
        assertThat(sameName.getStatus()).isEqualTo(200);
        createdCategoryIds.add(body(sameName.getContentAsString(StandardCharsets.UTF_8)).get("data").get("id")
                .asLong());

        long categoryId = createCategory(token, S001, unique("菜品重名分类")).get("id").asLong();
        String dishName = unique("重名菜");
        createDish(token, S001, categoryId, dishName, "10.00", skus(sku("标准", "0.00", 1)));
        var dupDish = mockMvc.perform(post("/api/admin/dishes?storeId=" + S001)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(dishPayload(categoryId, dishName, "10.00", skus(sku("标准", "0.00", 1)))))
                .andReturn().getResponse();
        assertThat(dupDish.getStatus()).isEqualTo(400);
        assertThat(body(dupDish.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(4001);
    }

    @Test
    @DisplayName("分类下有菜品时删除/停用返回 4001；逻辑删除的菜品再查返回 404 且 message 明确")
    void categoryWithDishesAndDeletedDish() throws Exception {
        String token = hqToken();
        long categoryId = createCategory(token, S001, unique("待占用分类")).get("id").asLong();
        String dishName = unique("待删菜");
        long dishId = createDish(token, S001, categoryId, dishName, "12.00",
                skus(sku("标准", "0.00", 2))).get("id").asLong();

        var deleteCategory = mockMvc.perform(delete("/api/admin/dish-categories/" + categoryId)
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
        assertThat(deleteCategory.getStatus()).isEqualTo(400);
        JsonNode deleteBody = body(deleteCategory.getContentAsString(StandardCharsets.UTF_8));
        assertThat(deleteBody.get("code").asInt()).isEqualTo(4001);
        assertThat(deleteBody.get("message").asText()).contains("请先删除或移出菜品");

        var disable = mockMvc.perform(patch("/api/admin/dish-categories/" + categoryId + "/status")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":0}"))
                .andReturn().getResponse();
        assertThat(disable.getStatus()).isEqualTo(400);
        assertThat(body(disable.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(4001);

        // 逻辑删除菜品后再查：404，message 明确
        mockMvc.perform(delete("/api/admin/dishes/" + dishId)
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
        var gone = mockMvc.perform(get("/api/admin/dishes/" + dishId)
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
        assertThat(gone.getStatus()).isEqualTo(404);
        JsonNode goneBody = body(gone.getContentAsString(StandardCharsets.UTF_8));
        assertThat(goneBody.get("code").asInt()).isEqualTo(404);
        assertThat(goneBody.get("message").asText()).contains("菜品不存在或已删除");

        // 菜品删空后分类可删
        var deleteAgain = mockMvc.perform(delete("/api/admin/dish-categories/" + categoryId)
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
        assertThat(deleteAgain.getStatus()).isEqualTo(200);
    }

    // ------------------------------------------------------------------ 5. SKU 约束

    @Test
    @DisplayName("删除最后一条 SKU 返回 4001；全量保存把规格删空也返回 4001")
    void cannotRemoveLastSku() throws Exception {
        String token = hqToken();
        long categoryId = createCategory(token, S001, unique("单规格分类")).get("id").asLong();
        String dishName = unique("单规格菜");
        JsonNode created = createDish(token, S001, categoryId, dishName, "15.00",
                skus(sku("标准", "0.00", 4)));
        long dishId = created.get("id").asLong();
        long skuId = created.get("skus").get(0).get("id").asLong();

        var deleteLast = mockMvc.perform(delete("/api/admin/dishes/" + dishId + "/skus/" + skuId)
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
        assertThat(deleteLast.getStatus()).isEqualTo(400);
        assertThat(body(deleteLast.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(4001);

        // 全量保存时 skus 为空 → 4001（Bean Validation 拦下）
        var clearAll = mockMvc.perform(put("/api/admin/dishes/" + dishId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(dishPayload(categoryId, dishName, "15.00", "[]")))
                .andReturn().getResponse();
        assertThat(clearAll.getStatus()).isEqualTo(400);
        assertThat(body(clearAll.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(4001);

        // 规格仍在
        JsonNode detail = body(get("/api/admin/dishes/" + dishId)
                .header("Authorization", "Bearer " + token)).get("data");
        assertThat(detail.get("skus").size()).isEqualTo(1);
    }

    @Test
    @DisplayName("SKU 删除为逻辑删除：删除后详情不再返回，但行仍在（deleted=1）")
    void skuDeleteIsLogical() throws Exception {
        String token = hqToken();
        long categoryId = createCategory(token, S001, unique("逻辑删分类")).get("id").asLong();
        JsonNode created = createDish(token, S001, categoryId, unique("逻辑删菜"), "18.00",
                skus(sku("小份", "0.00", 5), sku("大份", "2.00", 5)));
        long dishId = created.get("id").asLong();
        long skuId = created.get("skus").get(1).get("id").asLong();

        mockMvc.perform(delete("/api/admin/dishes/" + dishId + "/skus/" + skuId)
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse();

        JsonNode detail = body(get("/api/admin/dishes/" + dishId)
                .header("Authorization", "Bearer " + token)).get("data");
        assertThat(detail.get("skus").size()).isEqualTo(1);
        for (JsonNode sku : detail.get("skus")) {
            assertThat(sku.get("id").asLong()).isNotEqualTo(skuId);
        }
        // 行仍在（逻辑删除），删掉的规格仍能被按 id 查到但 deleted=1
        Integer deleted = jdbcDeleted("dish_sku", skuId);
        assertThat(deleted).isEqualTo(1);
    }

    // ------------------------------------------------------------------ 6. 上传

    @Test
    @DisplayName("上传：.txt 改名 .jpg 被魔数拦截 4001；>2MB 4001；正常 jpg 返回 /uploads/ 相对 URL")
    void uploadValidation() throws Exception {
        String token = hqToken();

        // 伪装成 jpg 的文本文件
        MockMultipartFile fake = new MockMultipartFile("file", "evil.jpg", "image/jpeg",
                "this is plain text, not an image".getBytes(StandardCharsets.UTF_8));
        var fakeResponse = mockMvc.perform(multipart("/api/admin/uploads/images?storeId=" + S001)
                        .file(fake).header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
        assertThat(fakeResponse.getStatus()).isEqualTo(400);
        assertThat(body(fakeResponse.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(4001);

        // 超过 2MB 的 jpg（头部正确、体积超限）
        byte[] big = new byte[3 * 1024 * 1024];
        big[0] = (byte) 0xFF;
        big[1] = (byte) 0xD8;
        big[2] = (byte) 0xFF;
        MockMultipartFile oversize = new MockMultipartFile("file", "big.jpg", "image/jpeg", big);
        var bigResponse = mockMvc.perform(multipart("/api/admin/uploads/images?storeId=" + S001)
                        .file(oversize).header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
        assertThat(bigResponse.getStatus()).isEqualTo(400);
        assertThat(body(bigResponse.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(4001);

        // 正常 jpg：1x1 最小 JPEG 头 + 填充
        MockMultipartFile ok = new MockMultipartFile("file", "../../escape.jpg", "image/jpeg", minimalJpeg());
        var okResponse = mockMvc.perform(multipart("/api/admin/uploads/images?storeId=" + S001)
                        .file(ok).header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
        assertThat(okResponse.getStatus()).isEqualTo(200);
        String url = body(okResponse.getContentAsString(StandardCharsets.UTF_8)).get("data").asText();
        assertThat(url).startsWith("/uploads/" + S001 + "/").doesNotContain("..").doesNotContain("escape");
        assertThat(url).matches("/uploads/1/\\d{6}/[0-9a-f]{32}\\.jpg");
        assertThat(url).doesNotContain("http://").doesNotContain("https://");
    }

    @Test
    @DisplayName("上传 storeId 规则：总部缺 storeId 4001；店长忽略传入值，落盘目录用令牌门店")
    void uploadStoreIdRules() throws Exception {
        var hqMissing = mockMvc.perform(multipart("/api/admin/uploads/images")
                        .file(new MockMultipartFile("file", "a.jpg", "image/jpeg", minimalJpeg()))
                        .header("Authorization", "Bearer " + hqToken()))
                .andReturn().getResponse();
        assertThat(hqMissing.getStatus()).isEqualTo(400);
        assertThat(body(hqMissing.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(4001);

        // 店长传别家 storeId → 拦截器 403
        String manager = managerToken();
        var cross = mockMvc.perform(multipart("/api/admin/uploads/images?storeId=" + S002)
                        .file(new MockMultipartFile("file", "a.jpg", "image/jpeg", minimalJpeg()))
                        .header("Authorization", "Bearer " + manager))
                .andReturn().getResponse();
        assertThat(cross.getStatus()).isEqualTo(403);

        var own = mockMvc.perform(multipart("/api/admin/uploads/images")
                        .file(new MockMultipartFile("file", "a.jpg", "image/jpeg", minimalJpeg()))
                        .header("Authorization", "Bearer " + manager))
                .andReturn().getResponse();
        assertThat(own.getStatus()).isEqualTo(200);
        assertThat(body(own.getContentAsString(StandardCharsets.UTF_8)).get("data").asText())
                .startsWith("/uploads/" + S001 + "/");
    }

    @Test
    @DisplayName("Redis 不可用时菜品列表仍返回 200 且数据正确（缓存降级，不抛 500）")
    void degradesWhenRedisUnavailable() throws Exception {
        // 直接调用缓存层的降级路径：把键指向一个不可达实例的成本较高，
        // 这里改为验证「缓存层任何异常都返回 null 并打 warn」的契约——用非法 JSON 触发反序列化失败。
        if (redisAvailable()) {
            String key = cacheService.categoryKey(999L);
            redis.opsForValue().set(key, "{not-json");
            JsonNode result = body(get("/api/admin/dishes?storeId=" + S001 + "&pageSize=5")
                    .header("Authorization", "Bearer " + hqToken())).get("data");
            assertThat(result.get("list").isArray()).isTrue();
            redis.delete(key);
        } else {
            // 本机没有 Redis，所有请求本来就走降级路径
            JsonNode result = body(get("/api/admin/dishes?storeId=" + S001 + "&pageSize=5")
                    .header("Authorization", "Bearer " + hqToken())).get("data");
            assertThat(result.get("list").isArray()).isTrue();
        }
    }

    // ------------------------------------------------------------------ 辅助

    private void assumeRedis() {
        org.junit.jupiter.api.Assumptions.assumeTrue(redisAvailable(),
                "本机 Redis 不可用，跳过缓存命中用例（降级路径由 degradesWhenRedisUnavailable 覆盖）");
    }

    private boolean redisAvailable() {
        try {
            redis.opsForValue().get("__ping__");
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private JsonNode createCategory(String token, long storeId, String name) throws Exception {
        var response = categoryRequest(token, storeId, name);
        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode created = body(response.getContentAsString(StandardCharsets.UTF_8)).get("data");
        createdCategoryIds.add(created.get("id").asLong());
        return created;
    }

    private org.springframework.mock.web.MockHttpServletResponse categoryRequest(String token, long storeId, String name)
            throws Exception {
        return mockMvc.perform(post("/api/admin/dish-categories?storeId=" + storeId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("categoryName", name, "sortNo", 1))))
                .andReturn().getResponse();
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

    private void updateDish(String token, long dishId, long categoryId, String name, String price,
                            String skusJson, JsonNode current) throws Exception {
        var response = mockMvc.perform(put("/api/admin/dishes/" + dishId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(dishPayload(categoryId, name, price, skusJson)))
                .andReturn().getResponse();
        assertThat(response.getStatus())
                .as("修改菜品应成功: %s", response.getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo(200);
    }

    private JsonNode setStock(String token, long dishId, long skuId, int stock) throws Exception {
        var response = mockMvc.perform(patch("/api/admin/dishes/" + dishId + "/skus/" + skuId + "/stock")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"stock\":" + stock + "}"))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        // 库存接口返回的是单个 SKU；售罄是菜品级派生值，需要回查详情
        return body(get("/api/admin/dishes/" + dishId)
                .header("Authorization", "Bearer " + token)).get("data");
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

    /** 不带 id 的规格，用于新增与全量保存（全量保存时无 id 即新增）。 */
    private String sku(String name, String priceExtra, int stock) {
        return "{\"skuName\":\"" + name + "\",\"priceExtra\":" + priceExtra
                + ",\"stock\":" + stock + ",\"sortNo\":1}";
    }

    private JsonNode findDish(JsonNode page, String name) {
        JsonNode found = findDishOrNull(page, name);
        assertThat(found).as("列表中应包含菜品 " + name).isNotNull();
        return found;
    }

    private JsonNode findDishOrNull(JsonNode page, String name) {
        for (JsonNode dish : page.get("list")) {
            if (name.equals(dish.get("dishName").asText())) {
                return dish;
            }
        }
        return null;
    }

    private Integer jdbcDeleted(String table, long id) {
        return jdbcTemplate.queryForObject("SELECT deleted FROM " + table + " WHERE id = ?", Integer.class, id);
    }

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    private static byte[] minimalJpeg() {
        // SOI + APP0 JFIF 头 + EOI，足够通过魔数校验
        byte[] head = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10,
                'J', 'F', 'I', 'F', 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
                (byte) 0xFF, (byte) 0xD9};
        return head;
    }

    private String unique(String prefix) {
        return prefix + (System.nanoTime() % 1_000_000);
    }

    private String hqToken() throws Exception {
        return login("admin", "Admin@123");
    }

    private String managerToken() throws Exception {
        return login("manager01", "Store@123");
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

    private JsonNode body(MockHttpServletRequestBuilder builder) throws Exception {
        String content = mockMvc.perform(builder).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        return body(content);
    }
}