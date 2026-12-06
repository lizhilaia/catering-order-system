package com.catering;

import com.catering.entity.BizOrder;
import com.catering.service.PushService;
import com.catering.service.TableLockService;
import com.catering.service.DishCacheService;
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
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * I-08 验收 4（契约侧）：<b>消息服务不可用时下单仍成功，仅推送缺失</b>。
 *
 * <p>用一颗抛异常的 {@link PushService} 桩模拟「消息服务整体不可用」——
 * 这是「关闭消息服务」的等价模拟（dev 实测覆盖的是另一件事：推送失败不影响下单，
 * 两者在证据里分开写，不互相冒充）。
 *
 * <p>下单链路 fail-closed 依赖 Redis：本类每个用例先确认 Redis 可用，不可用则整类跳过并如实标注「未覆盖」。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PushFailureIsolationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private DishCacheService cacheService;

    @Autowired
    private com.catering.security.QrSignUtil qrSignUtil;

    @MockBean
    private PushService pushService;

    private long storeId;
    private String storeCode;
    private long tableId;
    private long dishId;
    private long skuId;
    private final Set<String> redisKeys = new HashSet<>();

    @BeforeEach
    void setUp() {
        Assumptions.assumeTrue(redisAvailable(), "下单链路依赖 Redis（fail-closed），本机 Redis 不可用时跳过");
        storeCode = "S08F" + (System.nanoTime() % 100_000);
        storeId = seedStore(storeCode);
        tableId = seedTable(storeId, "A01", 0);
        long categoryId = seedCategory(storeId, "热菜");
        dishId = seedDish(storeId, categoryId, "宫保鸡丁", "12.00");
        skuId = seedSku(storeId, dishId, "微辣", "3.00", 10);
        redisKeys.clear();
        // 消息服务不可用：整颗 bean 的每个方法都抛
        doThrow(new IllegalStateException("消息服务不可用（测试桩）")).when(pushService).pushNewOrder(any(BizOrder.class));
    }

    @AfterEach
    void tearDown() {
        for (String key : redisKeys) {
            redis.delete(key);
        }
        jdbcTemplate.update("DELETE FROM order_item WHERE store_id = ?", storeId);
        jdbcTemplate.update("DELETE FROM biz_order WHERE store_id = ?", storeId);
        jdbcTemplate.update("DELETE FROM operation_log WHERE store_id = ?", storeId);
        jdbcTemplate.update("DELETE FROM dish_sku WHERE store_id = ?", storeId);
        jdbcTemplate.update("DELETE FROM dish WHERE store_id = ?", storeId);
        jdbcTemplate.update("DELETE FROM dish_category WHERE store_id = ?", storeId);
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ?", storeId);
        jdbcTemplate.update("DELETE FROM store WHERE id = ?", storeId);
    }

    @Test
    @DisplayName("消息服务不可用（PushService 抛异常）时下单仍成功：订单与明细落库、桌台置已下单、推送被调用过一次")
    void orderStillSucceedsWhenPushServiceThrows() throws Exception {
        String token = guestToken(storeId, tableId);
        String key = "i08-fail-" + System.nanoTime();

        MockHttpServletResponse response = postOrder(token, orderPayload(key, item(dishId, skuId, 2, "少辣")));

        assertThat(response.getStatus())
                .as("推送失败绝不能影响下单结果: %s", response.getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo(200);
        JsonNode data = body(response).get("data");
        String orderNo = data.get("orderNo").asText();
        assertThat(orderNo).startsWith(storeCode);
        assertThat(data.get("totalAmount").decimalValue()).isEqualByComparingTo("30.00");

        // 订单与明细真的落库了，桌台也置了已下单
        assertThat(count("SELECT COUNT(*) FROM biz_order WHERE order_no = ?", orderNo)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM order_item WHERE order_no = ?", orderNo)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM dining_table WHERE id = ?", Integer.class, tableId))
                .isEqualTo(2);

        // 推送确实被调用过（只是失败了），不是被跳过
        verify(pushService, times(1)).pushNewOrder(any(BizOrder.class));
        redisKeys.add(cacheService.stockKey(storeId, skuId));
        redisKeys.add(TableLockService.lockKey(storeId, tableId));
    }

    // ------------------------------------------------------------------ 工具

    private boolean redisAvailable() {
        try {
            redis.opsForValue().get("__ping__");
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private long seedStore(String code) {
        jdbcTemplate.update("DELETE FROM store WHERE store_code = ?", code);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, "
                + "deleted) VALUES (?, 'I08 降级测试店', '', '', 1, 0, 0)", code);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, code);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        return id;
    }

    private long seedTable(long storeId, String tableNo, int status) {
        jdbcTemplate.update("INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) "
                + "VALUES (?, ?, '测试区', ?, 4, 0)", storeId, tableNo, status);
        return jdbcTemplate.queryForObject("SELECT id FROM dining_table WHERE store_id = ? AND table_no = ? "
                + "AND deleted = 0", Long.class, storeId, tableNo);
    }

    private long seedCategory(long storeId, String name) {
        String unique = name + "-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO dish_category (store_id, category_name, sort_no, status, deleted) "
                + "VALUES (?, ?, 1, 1, 0)", storeId, unique);
        return jdbcTemplate.queryForObject("SELECT id FROM dish_category WHERE store_id = ? AND category_name = ? "
                + "AND deleted = 0", Long.class, storeId, unique);
    }

    private long seedDish(long storeId, long categoryId, String name, String price) {
        String unique = name + "-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO dish (store_id, category_id, dish_name, image_url, price, unit, description, "
                + "status, sort_no, deleted) VALUES (?, ?, ?, '', ?, '份', '', 1, 1, 0)",
                storeId, categoryId, unique, new BigDecimal(price));
        return jdbcTemplate.queryForObject("SELECT id FROM dish WHERE store_id = ? AND dish_name = ? AND deleted = 0",
                Long.class, storeId, unique);
    }

    private long seedSku(long storeId, long dishId, String name, String extra, int stock) {
        jdbcTemplate.update("INSERT INTO dish_sku (store_id, dish_id, sku_name, price_extra, stock, status, sort_no, "
                + "deleted) VALUES (?, ?, ?, ?, ?, 1, 1, 0)",
                storeId, dishId, name, new BigDecimal(extra), stock);
        return jdbcTemplate.queryForObject("SELECT id FROM dish_sku WHERE dish_id = ? AND sku_name = ? AND deleted = 0",
                Long.class, dishId, name);
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }

    private String guestToken(long storeId, long tableId) throws Exception {
        String payload = objectMapper.writeValueAsString(
                Map.of("storeId", storeId, "tableId", tableId, "sig", qrSignUtil.sign(storeId, tableId)));
        MockHttpServletResponse response = mockMvc.perform(post("/api/customer/guest-token")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        return body(response).get("data").get("token").asText();
    }

    private MockHttpServletResponse postOrder(String token, String payload) throws Exception {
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

    private JsonNode body(MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }
}
