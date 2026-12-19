package com.catering;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 总部统一菜库（模板 + 门店下发/覆盖）契约测试。
 * 模板行位于 store_id=0；门店行按 template_id 幂等更新，保留门店库存与上下架状态。
 * 只写测试库，按模板主键与测试门店精确清理。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DishTemplateTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<Long> templateCategories = new ArrayList<>();
    private final List<Long> templateDishes = new ArrayList<>();
    private final List<Long> templateSkus = new ArrayList<>();
    private final List<Long> storeIds = new ArrayList<>();
    private final List<String> storeNames = new ArrayList<>();
    private final List<Long> createdUsers = new ArrayList<>();

    private String hqToken;
    private String managerToken;
    private long managerStoreId;

    @BeforeEach
    void setUp() throws Exception {
        hqToken = login("HQ_ADMIN", "admin", "Admin@123", 0L);
        managerStoreId = seedStore("DTM" + (System.nanoTime() % 100_000));
        managerToken = login("MANAGER", "manager01", "Store@123", managerStoreId);
    }

    @AfterEach
    void cleanUp() {
        for (Long storeId : storeIds) {
            List<Long> localDishIds = jdbcTemplate.queryForList(
                    "SELECT id FROM dish WHERE store_id = ?", Long.class, storeId);
            List<Long> localCatIds = jdbcTemplate.queryForList(
                    "SELECT id FROM dish_category WHERE store_id = ?", Long.class, storeId);
            List<Long> localSkuIds = jdbcTemplate.queryForList(
                    "SELECT id FROM dish_sku WHERE store_id = ?", Long.class, storeId);
            deleteLogs(localDishIds, localCatIds, localSkuIds);
            jdbcTemplate.update("DELETE FROM dish_sku WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM dish WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM dish_category WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM operation_log WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM store WHERE id = ?", storeId);
        }
        for (String storeName : storeNames) {
            jdbcTemplate.update("DELETE FROM operation_log WHERE action = 'DISH_TEMPLATE_PUBLISH' "
                    + "AND detail LIKE CONCAT('%', ?, '%')", storeName);
        }
        deleteLogs(templateDishes, templateCategories, templateSkus);
        for (Long skuId : templateSkus) {
            jdbcTemplate.update("DELETE FROM dish_sku WHERE id = ?", skuId);
        }
        for (Long dishId : templateDishes) {
            jdbcTemplate.update("DELETE FROM dish_sku WHERE dish_id = ?", dishId);
            jdbcTemplate.update("DELETE FROM dish WHERE id = ?", dishId);
        }
        for (Long catId : templateCategories) {
            jdbcTemplate.update("DELETE FROM dish_category WHERE id = ?", catId);
        }
        for (Long userId : createdUsers) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        storeIds.clear();
        storeNames.clear();
        templateCategories.clear();
        templateDishes.clear();
        templateSkus.clear();
        createdUsers.clear();
    }

    private void deleteLogs(List<Long> dishIds, List<Long> catIds, List<Long> skuIds) {
        deleteObjectLogs("dish", dishIds);
        deleteObjectLogs("dish_category", catIds);
        deleteObjectLogs("dish_sku", skuIds);
    }

    private void deleteObjectLogs(String objectType, List<Long> ids) {
        for (Long id : ids) {
            jdbcTemplate.update("DELETE FROM operation_log WHERE object_type = ? AND object_id = ?", objectType, id);
        }
    }

    // ------------------------------------------------------------------ 下发

    @Test
    @DisplayName("总部维护模板并下发：门店按模板创建分类/菜品/规格，template_id 关联正确，新规格取默认库存")
    void publishesTemplateToStore() throws Exception {
        long tplCat = createTemplateCategory("T21 模板热菜");
        long tplDish = createTemplateDish(tplCat, "T21 模板宫保鸡丁", "12.00",
                new SkuSeed("小份", "0.00"), new SkuSeed("大份", "5.00"));
        List<Long> tplSkuIds = templateSkusOf(tplDish);
        assertThat(tplSkuIds).hasSize(2);

        long storeId = seedStore("T21S" + (System.nanoTime() % 100_000));
        var response = publish(List.of(storeId), 66);
        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        JsonNode result = body(response).get("data").get("results").get(0);
        assertThat(result.get("storeId").asLong()).isEqualTo(storeId);
        assertThat(result.get("categoriesCreated").asInt()).isEqualTo(1);
        assertThat(result.get("categoriesUpdated").asInt()).isZero();
        assertThat(result.get("dishesCreated").asInt()).isEqualTo(1);
        assertThat(result.get("dishesUpdated").asInt()).isZero();
        assertThat(result.get("skusCreated").asInt()).isEqualTo(2);
        assertThat(result.get("skusUpdated").asInt()).isZero();

        Map<String, Object> dish = jdbcTemplate.queryForMap(
                "SELECT * FROM dish WHERE store_id = ? AND dish_name = ?", storeId, "T21 模板宫保鸡丁");
        assertThat(((Number) dish.get("template_id")).longValue()).isEqualTo(tplDish);
        assertThat((BigDecimal) dish.get("price")).isEqualByComparingTo("12.00");
        assertThat(((Number) dish.get("status")).intValue()).isEqualTo(1);
        long localDishId = ((Number) dish.get("id")).longValue();
        long localCatId = ((Number) dish.get("category_id")).longValue();
        Long localCatTemplate = jdbcTemplate.queryForObject(
                "SELECT template_id FROM dish_category WHERE id = ?", Long.class, localCatId);
        assertThat(localCatTemplate).isEqualTo(tplCat);

        List<Map<String, Object>> skus = jdbcTemplate.queryForList(
                "SELECT * FROM dish_sku WHERE dish_id = ? ORDER BY sort_no, id", localDishId);
        assertThat(skus).hasSize(2);
        assertThat((String) skus.get(0).get("sku_name")).isEqualTo("小份");
        assertThat(((Number) skus.get(0).get("stock")).intValue()).isEqualTo(66);
        assertThat((String) skus.get(1).get("sku_name")).isEqualTo("大份");
        assertThat((BigDecimal) skus.get(1).get("price_extra")).isEqualByComparingTo("5.00");
        assertThat(((Number) skus.get(1).get("template_id")).longValue()).isIn(tplSkuIds);

        // 下发后门店菜单接口可见（缓存已失效，按门店查询返回新菜）
        var list = mockMvc.perform(get("/api/admin/dishes")
                        .header("Authorization", "Bearer " + hqToken)
                        .param("storeId", String.valueOf(storeId)))
                .andReturn().getResponse();
        assertThat(list.getStatus()).isEqualTo(200);
        assertThat(body(list).get("data").get("list").toString()).contains("T21 模板宫保鸡丁");
    }

    @Test
    @DisplayName("再次下发：覆盖模板字段（价格/规格加价），保留门店上下架状态与库存，不重复建菜")
    void republishOverwritesTemplateFieldsButKeepsLocalState() throws Exception {
        long tplCat = createTemplateCategory("T21 模板主食");
        long tplDish = createTemplateDish(tplCat, "T21 模板炒饭", "15.00",
                new SkuSeed("标准", "0.00"));
        long storeId = seedStore("T21R" + (System.nanoTime() % 100_000));
        assertThat(publish(List.of(storeId), 50).getStatus()).isEqualTo(200);

        Map<String, Object> local = jdbcTemplate.queryForMap(
                "SELECT * FROM dish WHERE store_id = ? AND template_id = ?", storeId, tplDish);
        long localDishId = ((Number) local.get("id")).longValue();
        long localSkuId = jdbcTemplate.queryForObject(
                "SELECT id FROM dish_sku WHERE dish_id = ?", Long.class, localDishId);
        // 门店本地覆盖：下架菜品、把库存改成 7
        jdbcTemplate.update("UPDATE dish SET status = 0 WHERE id = ?", localDishId);
        jdbcTemplate.update("UPDATE dish_sku SET stock = 7, price_extra = 9.99 WHERE id = ?", localSkuId);
        // 总部改模板：基础价 15→18，规格加价 0→3
        jdbcTemplate.update("UPDATE dish SET price = 18.00 WHERE id = ?", tplDish);
        jdbcTemplate.update("UPDATE dish_sku SET price_extra = 3.00 WHERE dish_id = ?", tplDish);

        var response = publish(List.of(storeId), 50);
        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode result = body(response).get("data").get("results").get(0);
        assertThat(result.get("categoriesCreated").asInt()).isZero();
        assertThat(result.get("categoriesUpdated").asInt()).isEqualTo(1);
        assertThat(result.get("dishesCreated").asInt()).isZero();
        assertThat(result.get("dishesUpdated").asInt()).isEqualTo(1);
        assertThat(result.get("skusCreated").asInt()).isZero();
        assertThat(result.get("skusUpdated").asInt()).isEqualTo(1);

        Map<String, Object> dish = jdbcTemplate.queryForMap("SELECT * FROM dish WHERE id = ?", localDishId);
        assertThat((BigDecimal) dish.get("price")).isEqualByComparingTo("18.00");
        assertThat(((Number) dish.get("status")).intValue()).as("门店下架状态应保留").isZero();
        Map<String, Object> sku = jdbcTemplate.queryForMap("SELECT * FROM dish_sku WHERE id = ?", localSkuId);
        assertThat((BigDecimal) sku.get("price_extra")).isEqualByComparingTo("3.00");
        assertThat(((Number) sku.get("stock")).intValue()).as("门店库存应保留").isEqualTo(7);
        assertThat(count("SELECT COUNT(*) FROM dish WHERE store_id = ? AND template_id = ?", storeId, tplDish))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("首次下发可按同名认领门店既有分类/菜品/规格：存量库存保留，缺失规格按默认库存新建")
    void adoptsSameNameLocalItems() throws Exception {
        long tplCat = createTemplateCategory("T21 认领热菜");
        long tplDish = createTemplateDish(tplCat, "T21 认领回锅肉", "20.00",
                new SkuSeed("小份", "0.00"), new SkuSeed("大份", "4.00"));
        long storeId = seedStore("T21A" + (System.nanoTime() % 100_000));
        // 门店先自建同名分类/菜品/规格（template_id=0）
        jdbcTemplate.update("INSERT INTO dish_category (store_id, template_id, category_name, sort_no, status, deleted) "
                + "VALUES (?, 0, ?, 9, 1, 0)", storeId, "T21 认领热菜");
        long localCat = jdbcTemplate.queryForObject(
                "SELECT id FROM dish_category WHERE store_id = ? AND category_name = ?", Long.class, storeId, "T21 认领热菜");
        jdbcTemplate.update("INSERT INTO dish (store_id, template_id, category_id, dish_name, image_url, price, unit, "
                + "description, status, sort_no, deleted) VALUES (?, 0, ?, ?, '', 22.00, '份', '', 1, 9, 0)",
                storeId, localCat, "T21 认领回锅肉");
        long localDish = jdbcTemplate.queryForObject(
                "SELECT id FROM dish WHERE store_id = ? AND dish_name = ?", Long.class, storeId, "T21 认领回锅肉");
        jdbcTemplate.update("INSERT INTO dish_sku (store_id, template_id, dish_id, sku_name, price_extra, stock, status, "
                + "sort_no, deleted) VALUES (?, 0, ?, '小份', 0.00, 3, 1, 1, 0)", storeId, localDish);

        var response = publish(List.of(storeId), 25);
        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        JsonNode result = body(response).get("data").get("results").get(0);
        assertThat(result.get("categoriesUpdated").asInt()).isEqualTo(1);
        assertThat(result.get("dishesUpdated").asInt()).isEqualTo(1);
        assertThat(result.get("skusUpdated").asInt()).isEqualTo(1);
        assertThat(result.get("skusCreated").asInt()).isEqualTo(1);

        assertThat(jdbcTemplate.queryForObject("SELECT template_id FROM dish_category WHERE id = ?",
                Long.class, localCat)).isEqualTo(tplCat);
        Map<String, Object> dish = jdbcTemplate.queryForMap("SELECT * FROM dish WHERE id = ?", localDish);
        assertThat(((Number) dish.get("template_id")).longValue()).isEqualTo(tplDish);
        assertThat((BigDecimal) dish.get("price")).isEqualByComparingTo("20.00");

        List<Map<String, Object>> skus = jdbcTemplate.queryForList(
                "SELECT * FROM dish_sku WHERE dish_id = ? ORDER BY sort_no, id", localDish);
        assertThat(skus).hasSize(2);
        assertThat((String) skus.get(0).get("sku_name")).isEqualTo("小份");
        assertThat(((Number) skus.get(0).get("stock")).intValue()).as("认领的存量库存保留").isEqualTo(3);
        assertThat(((Number) skus.get(0).get("template_id")).longValue()).isPositive();
        assertThat((String) skus.get(1).get("sku_name")).isEqualTo("大份");
        assertThat(((Number) skus.get(1).get("stock")).intValue()).isEqualTo(25);
    }

    // ------------------------------------------------------------------ 权限与参数

    @Test
    @DisplayName("权限与参数：经理/收银员不可下发；空门店、非法门店、默认库存非法均 4001；店长读模板 403")
    void permissionsAndValidation() throws Exception {
        long tplCat = createTemplateCategory("T21 校验分类");
        createTemplateDish(tplCat, "T21 校验菜", "10.00", new SkuSeed("标准", "0.00"));
        long storeId = seedStore("T21P" + (System.nanoTime() % 100_000));
        long emptyStore = 999_999_999L;

        var managerPublish = publishAs(managerToken, List.of(storeId), 10);
        assertThat(managerPublish.getStatus()).isEqualTo(403);

        var noToken = mockMvc.perform(post("/api/admin/dish-templates/publish")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("storeIds", List.of(storeId)))))
                .andReturn().getResponse();
        assertThat(noToken.getStatus()).isEqualTo(401);

        List<Map<String, Object>> badPayloads = new ArrayList<>();
        badPayloads.add(Map.of("storeIds", List.of()));
        badPayloads.add(Map.of("storeIds", List.of(emptyStore)));
        badPayloads.add(Map.of("storeIds", List.of(0)));
        badPayloads.add(Map.of("storeIds", List.of(storeId), "defaultStock", -1));
        badPayloads.add(Map.of("storeIds", List.of(storeId), "defaultStock", 1_000_000));
        for (Map<String, Object> payload : badPayloads) {
            var response = mockMvc.perform(post("/api/admin/dish-templates/publish")
                            .header("Authorization", "Bearer " + hqToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(payload)))
                    .andReturn().getResponse();
            assertThat(response.getStatus()).as("payload=%s", payload).isEqualTo(400);
            assertThat(body(response).get("code").asInt()).isEqualTo(4001);
        }

        var managerReadTemplate = mockMvc.perform(get("/api/admin/dishes")
                        .header("Authorization", "Bearer " + managerToken).param("storeId", "0"))
                .andReturn().getResponse();
        assertThat(managerReadTemplate.getStatus()).isEqualTo(403);

        var hqReadTemplate = mockMvc.perform(get("/api/admin/dishes")
                        .header("Authorization", "Bearer " + hqToken).param("storeId", "0"))
                .andReturn().getResponse();
        assertThat(hqReadTemplate.getStatus()).isEqualTo(200);
        assertThat(body(hqReadTemplate).get("data").get("list").toString()).contains("T21 校验菜");
    }

    // ------------------------------------------------------------------ 辅助

    private long createTemplateCategory(String name) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("categoryName", name);
        payload.put("sortNo", 1);
        var response = mockMvc.perform(post("/api/admin/dish-categories")
                        .header("Authorization", "Bearer " + hqToken)
                        .param("storeId", "0")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andReturn().getResponse();
        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        long id = body(response).get("data").get("id").asLong();
        templateCategories.add(id);
        return id;
    }

    private long createTemplateDish(long categoryId, String name, String price, SkuSeed... skus) throws Exception {
        List<Map<String, Object>> skuPayloads = new ArrayList<>();
        int sort = 1;
        for (SkuSeed sku : skus) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("skuName", sku.name());
            item.put("priceExtra", new BigDecimal(sku.extra()));
            item.put("stock", 0);
            item.put("sortNo", sort++);
            skuPayloads.add(item);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("categoryId", categoryId);
        payload.put("dishName", name);
        payload.put("imageUrl", "");
        payload.put("price", new BigDecimal(price));
        payload.put("unit", "份");
        payload.put("description", "");
        payload.put("sortNo", 1);
        payload.put("skus", skuPayloads);
        var response = mockMvc.perform(post("/api/admin/dishes")
                        .header("Authorization", "Bearer " + hqToken)
                        .param("storeId", "0")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andReturn().getResponse();
        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        long id = body(response).get("data").get("id").asLong();
        templateDishes.add(id);
        templateSkus.addAll(templateSkusOf(id));
        return id;
    }

    private List<Long> templateSkusOf(long dishId) {
        return jdbcTemplate.queryForList("SELECT id FROM dish_sku WHERE dish_id = ? AND store_id = 0 ORDER BY id",
                Long.class, dishId);
    }

    private org.springframework.mock.web.MockHttpServletResponse publish(List<Long> storeIds, int defaultStock)
            throws Exception {
        return publishAs(hqToken, storeIds, defaultStock);
    }

    private org.springframework.mock.web.MockHttpServletResponse publishAs(String token, List<Long> storeIds,
                                                                          int defaultStock) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("storeIds", storeIds);
        payload.put("defaultStock", defaultStock);
        MockHttpServletRequestBuilder request = post("/api/admin/dish-templates/publish")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(payload));
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private long seedStore(String code) {
        String name = "TB " + code;
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id IN (SELECT id FROM store WHERE store_code = ?)",
                code);
        jdbcTemplate.update("DELETE FROM store WHERE store_code = ?", code);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, "
                + "deleted) VALUES (?, ?, '', '', 1, 0, 0)", code, name);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, code);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        storeIds.add(id);
        storeNames.add(name);
        return id;
    }

    private String login(String role, String templateUsername, String password, long targetStore) throws Exception {
        String username = "dt_" + role.toLowerCase() + "_" + (System.nanoTime() % 1_000_000);
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                        + "status, deleted) SELECT ?, password, ?, '', ?, ?, 1, 0 FROM sys_user WHERE username = ?",
                username, "T21 " + role, role, targetStore, templateUsername);
        Long userId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        createdUsers.add(userId);
        String payload = objectMapper.writeValueAsString(Map.of("username", username, "password", password));
        String content = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body(content).get("data")).as("登录应成功: %s", content).isNotNull();
        return body(content).get("data").get("token").asText();
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }

    private JsonNode body(org.springframework.mock.web.MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode body(String json) throws Exception {
        return objectMapper.readTree(json);
    }

    private record SkuSeed(String name, String extra) {
    }
}
