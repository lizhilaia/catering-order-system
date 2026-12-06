package com.catering;

import com.catering.common.OrderStatus;
import com.catering.service.PushService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * POS 开单与改单契约测试（I-12）。
 *
 * <h3>锁住的语义</h3>
 * <ul>
 *   <li>前台开单 source=2、status=0，桌台置 2；库存 DB 条件扣减 + Redis 预扣两侧一致；</li>
 *   <li>同一幂等键重复提交返回同一张单，明细与库存都不翻倍；</li>
 *   <li>加菜/改量/退菜复用 I-06 的预扣与条件扣减；退菜置 status=3 保留快照并回补两侧库存；</li>
 *   <li>退掉最后一条有效明细 → 4001，不允许退成空单；</li>
 *   <li>订单 2 已出餐后改单一律 4004，message 带当前标签；</li>
 *   <li>改单推送 ORDER_STATUS(old=当前, new=当前)，KDS 据此重拉；桌台已 2 时再开单不重复推 TABLE_STATUS；</li>
 *   <li>权限与门店：401 / 总部 403 / 带 storeId 参数或头 4001 / 总部+storeId → 4001。</li>
 * </ul>
 *
 * <p>{@link PushService} 被 mock，用于断言推送调用；只写测试库 {@code catering_order_test_iso}，
 * 每个用例自建门店/账号/菜品/规格，{@link #cleanUp()} 精确清理（含 Redis 库存键）。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PosOrderTest {

    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redis;

    @MockBean
    private PushService pushService;

    private long storeId;
    private String storeCode;
    private String cashierToken;
    private String cashierName;
    private String managerToken;
    private long dishId;
    private long skuId;
    private final List<Long> createdStores = new ArrayList<>();
    private final List<Long> createdUsers = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        storeCode = "S12" + (System.nanoTime() % 100_000);
        storeId = seedStore(storeCode);
        Credential cashier = tokenFor("CASHIER", "cashier01", "Cashier@123", "I12 收银员");
        cashierToken = cashier.token();
        cashierName = cashier.username();
        managerToken = tokenFor("MANAGER", "manager01", "Store@123", "I12 店长").token();
        seedDishAndSku("招牌菜", new BigDecimal("10.00"), 50);
    }

    @AfterEach
    void cleanUp() {
        redis.delete(stockKey());
        List<Long> stores = new ArrayList<>(createdStores);
        stores.add(storeId);
        for (Long id : stores) {
            jdbcTemplate.update("DELETE FROM payment_record WHERE store_id = ?", id);
            jdbcTemplate.update("DELETE FROM order_item WHERE store_id = ?", id);
            jdbcTemplate.update("DELETE FROM biz_order WHERE store_id = ?", id);
            jdbcTemplate.update("DELETE FROM operation_log WHERE store_id = ?", id);
            jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ?", id);
            jdbcTemplate.update("DELETE FROM dish_sku WHERE store_id = ?", id);
            jdbcTemplate.update("DELETE FROM dish WHERE store_id = ?", id);
            jdbcTemplate.update("DELETE FROM store WHERE id = ?", id);
        }
        for (Long userId : createdUsers) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
    }

    // ------------------------------------------------------------------ 菜单与开单

    @Test
    @DisplayName("菜单返回本店在售菜品与规格，价格为服务端售价")
    void menuReturnsDishesWithSkus() throws Exception {
        var response = get0("/api/pos/order/menu", cashierToken, null, null);
        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode data = body(response).get("data");
        JsonNode dish = data.get("dishes").get(0);
        assertThat(dish.get("id").asLong()).isEqualTo(dishId);
        assertThat(dish.get("dishName").asText()).isEqualTo("招牌菜");
        assertThat(dish.get("skus").get(0).get("price").decimalValue())
                .isEqualByComparingTo(new BigDecimal("10.00"));
    }

    @Test
    @DisplayName("前台开单：source=2、status=0、桌台置 2；DB 与 Redis 库存各扣 2；日志记前台开单")
    void openCreatesPosOrderAndDeductsStock() throws Exception {
        long tableId = seedTable("P-A01", 1);
        JsonNode order = okOpen(tableId, "k-" + SEQ.incrementAndGet(), 2);

        assertThat(order.get("source").asInt()).isEqualTo(2);
        assertThat(order.get("status").asInt()).isZero();
        assertThat(order.get("statusLabel").asText()).isEqualTo("待接单");
        assertThat(order.get("totalAmount").decimalValue()).isEqualByComparingTo(new BigDecimal("20.00"));
        assertThat(order.get("payAmount").decimalValue()).isEqualByComparingTo(new BigDecimal("20.00"));
        assertThat(tableStatus(tableId)).isEqualTo(2);
        assertThat(dbStock()).isEqualTo(48);
        assertThat(redisStock()).isEqualTo(48);

        Map<String, Object> log = latestLog(order.get("id").asLong());
        assertThat(log.get("action")).isEqualTo("前台开单");
        assertThat(log.get("object_type")).isEqualTo("biz_order");
        assertThat(log.get("username")).isEqualTo(cashierName);
        assertThat(String.valueOf(log.get("detail"))).contains("前台开单", "合计 20.00");
    }

    @Test
    @DisplayName("幂等：同一 idempotentKey 二次提交返回同一订单号，明细与库存都不翻倍")
    void openIsIdempotent() throws Exception {
        long tableId = seedTable("P-A02", 1);
        String key = "k-idem-" + SEQ.incrementAndGet();
        JsonNode first = okOpen(tableId, key, 2);
        JsonNode second = okOpen(tableId, key, 2);

        assertThat(second.get("orderNo").asText()).isEqualTo(first.get("orderNo").asText());
        assertThat(second.get("items")).hasSize(1);
        assertThat(dbStock()).isEqualTo(48);
        assertThat(itemCount(first.get("id").asLong())).isEqualTo(1);
    }

    @Test
    @DisplayName("空闲桌不允许开单（请先开台）；待结账桌不允许开单，均 4002 且带标签")
    void openRejectsIdleAndPendingPaymentTable() throws Exception {
        long idle = seedTable("P-A03", 0);
        var response = open(idle, "k-" + SEQ.incrementAndGet(), 1, cashierToken, null, null);
        assertThat(response.getStatus()).isEqualTo(400);
        JsonNode body = body(response);
        assertThat(body.get("code").asInt()).isEqualTo(4002);
        assertThat(body.get("message").asText()).contains("「空闲」", "不允许开单", "请先开台");
        assertThat(body.get("data").isNull()).isTrue();

        long paying = seedTable("P-A04", 3);
        var second = open(paying, "k-" + SEQ.incrementAndGet(), 1, cashierToken, null, null);
        assertThat(second.getStatus()).isEqualTo(400);
        assertThat(body(second).get("message").asText()).contains("「待结账」", "不允许开单");
    }

    // ------------------------------------------------------------------ 加菜 / 改量 / 退菜 / 备注

    @Test
    @DisplayName("加菜：金额重算、库存再扣、推 ORDER_STATUS(old=0,new=0) 让 KDS 重拉")
    void addItemsDeductsStockAndPushesSameStatus() throws Exception {
        long tableId = seedTable("P-B01", 1);
        JsonNode order = okOpen(tableId, "k-" + SEQ.incrementAndGet(), 1);
        long orderId = order.get("id").asLong();
        String orderNo = order.get("orderNo").asText();

        JsonNode updated = okPost("/api/pos/order/" + orderId + "/items", cashierToken,
                Map.of("items", List.of(item(2, null))));
        assertThat(updated.get("totalAmount").decimalValue()).isEqualByComparingTo(new BigDecimal("30.00"));
        assertThat(updated.get("items")).hasSize(2);
        assertThat(dbStock()).isEqualTo(47);
        assertThat(redisStock()).isEqualTo(47);
        verify(pushService, times(1)).pushOrderStatusAfterCommit(storeId, orderNo, 0, 0);
    }

    @Test
    @DisplayName("同桌第二张单：桌台已是 2 时不再推 TABLE_STATUS(2)")
    void secondOrderOnOrderedTableDoesNotPushTableStatus() throws Exception {
        long tableId = seedTable("P-B02", 1);
        okOpen(tableId, "k-" + SEQ.incrementAndGet(), 1);
        verify(pushService, times(1)).pushTableStatusAfterCommit(storeId, tableId, 2);

        okOpen(tableId, "k-" + SEQ.incrementAndGet(), 1);
        // 仍然是 1 次：第二张单桌台状态没变化
        verify(pushService, times(1)).pushTableStatusAfterCommit(storeId, tableId, 2);
    }

    @Test
    @DisplayName("改数量：2→5 扣 3，5→1 回补 4；金额随数量重算，DB 与 Redis 一致")
    void changeQuantityDeductsAndRestoresStock() throws Exception {
        long tableId = seedTable("P-B03", 1);
        JsonNode order = okOpen(tableId, "k-" + SEQ.incrementAndGet(), 2);
        long orderId = order.get("id").asLong();
        long itemId = order.get("items").get(0).get("id").asLong();
        assertThat(dbStock()).isEqualTo(48);

        JsonNode five = okPatch("/api/pos/order/" + orderId + "/items/" + itemId, cashierToken,
                Map.of("quantity", 5));
        assertThat(five.get("totalAmount").decimalValue()).isEqualByComparingTo(new BigDecimal("50.00"));
        assertThat(dbStock()).isEqualTo(45);
        assertThat(redisStock()).isEqualTo(45);

        JsonNode one = okPatch("/api/pos/order/" + orderId + "/items/" + itemId, cashierToken,
                Map.of("quantity", 1));
        assertThat(one.get("totalAmount").decimalValue()).isEqualByComparingTo(new BigDecimal("10.00"));
        assertThat(dbStock()).isEqualTo(49);
        assertThat(redisStock()).isEqualTo(49);
    }

    @Test
    @DisplayName("退菜：最后一条有效明细拒绝（4001）；有第二条时置 3、金额重算、库存回补")
    void returnRejectsEmptyOrderThenRestoresStock() throws Exception {
        long tableId = seedTable("P-B04", 1);
        JsonNode order = okOpen(tableId, "k-" + SEQ.incrementAndGet(), 2);
        long orderId = order.get("id").asLong();
        long firstItem = order.get("items").get(0).get("id").asLong();

        var rejected = submitJson("/api/pos/order/" + orderId + "/items/" + firstItem + "/return", cashierToken,
                null, null, null);
        assertThat(rejected.getStatus()).isEqualTo(400);
        assertThat(body(rejected).get("code").asInt()).isEqualTo(4001);
        assertThat(body(rejected).get("message").asText()).contains("不能把订单退成空单");
        assertThat(itemStatus(firstItem)).isZero();

        JsonNode twoItems = okPost("/api/pos/order/" + orderId + "/items", cashierToken,
                Map.of("items", List.of(item(1, null))));
        assertThat(dbStock()).isEqualTo(47);

        JsonNode afterReturn = okPost("/api/pos/order/" + orderId + "/items/" + firstItem + "/return",
                cashierToken, null);
        assertThat(itemStatus(firstItem)).isEqualTo(3);
        assertThat(afterReturn.get("totalAmount").decimalValue()).isEqualByComparingTo(new BigDecimal("10.00"));
        assertThat(afterReturn.get("items")).hasSize(2);
        assertThat(dbStock()).isEqualTo(49);
        assertThat(redisStock()).isEqualTo(49);
    }

    @Test
    @DisplayName("已出餐（2）改单一律 4004，message 带「已出餐」，明细与金额不变")
    void modifyRejectedOnReadyOrder() throws Exception {
        long tableId = seedTable("P-B05", 1);
        JsonNode order = okOpen(tableId, "k-" + SEQ.incrementAndGet(), 1);
        long orderId = order.get("id").asLong();
        jdbcTemplate.update("UPDATE biz_order SET status = 2 WHERE id = ?", orderId);

        var response = submitJson("/api/pos/order/" + orderId + "/items", cashierToken,
                Map.of("items", List.of(item(1, null))), null, null);
        assertThat(response.getStatus()).isEqualTo(400);
        JsonNode body = body(response);
        assertThat(body.get("code").asInt()).isEqualTo(4004);
        assertThat(body.get("message").asText()).contains("「已出餐」", "不允许改单");
        assertThat(dbStock()).isEqualTo(49);
    }

    @Test
    @DisplayName("改备注：DB 更新，推 ORDER_STATUS(old=1,new=1)")
    void updateRemarkPushesSameStatus() throws Exception {
        long tableId = seedTable("P-B06", 1);
        JsonNode order = okOpen(tableId, "k-" + SEQ.incrementAndGet(), 1);
        long orderId = order.get("id").asLong();
        jdbcTemplate.update("UPDATE biz_order SET status = 1 WHERE id = ?", orderId);

        JsonNode updated = okPatch("/api/pos/order/" + orderId, cashierToken, Map.of("remark", "少放辣"));
        assertThat(updated.get("remark").asText()).isEqualTo("少放辣");
        assertThat(remarkOf(orderId)).isEqualTo("少放辣");
        verify(pushService, times(1))
                .pushOrderStatusAfterCommit(storeId, order.get("orderNo").asText(), 1, 1);
    }

    // ------------------------------------------------------------------ 权限与门店

    @Test
    @DisplayName("无令牌 401；总部 403；带 storeId 参数或头 4001；总部+storeId 先 4001")
    void permissionAndStoreIdContract() throws Exception {
        long tableId = seedTable("P-C01", 1);

        var anonymous = mockMvc.perform(get("/api/pos/order/menu")).andReturn().getResponse();
        assertThat(anonymous.getStatus()).isEqualTo(401);

        String hqToken = hqToken();
        var hq = get0("/api/pos/order/menu", hqToken, null, null);
        assertThat(hq.getStatus()).isEqualTo(403);
        assertThat(body(hq).get("message").asText()).contains("总部");

        var withParam = get0("/api/pos/order/menu", cashierToken, null, String.valueOf(storeId));
        assertThat(withParam.getStatus()).isEqualTo(400);
        assertThat(body(withParam).get("code").asInt()).isEqualTo(4001);

        var withHeader = get0("/api/pos/order/menu", cashierToken, storeId, null);
        assertThat(withHeader.getStatus()).isEqualTo(400);

        var openWithHeader = open(tableId, "k-" + SEQ.incrementAndGet(), 1, cashierToken, -1L, null);
        assertThat(openWithHeader.getStatus()).isEqualTo(400);
        assertThat(body(openWithHeader).get("code").asInt()).isEqualTo(4001);

        // 组合：总部 + storeId → 4001（门店参数先于总部判定），与 KDS / I-11 一致
        var hqWithStore = get0("/api/pos/order/menu", hqToken, null, String.valueOf(storeId));
        assertThat(hqWithStore.getStatus()).isEqualTo(400);
        assertThat(body(hqWithStore).get("code").asInt()).isEqualTo(4001);
    }

    @Test
    @DisplayName("他店订单 403；不存在 404；他店桌台开单 403")
    void crossStoreAndMissingResources() throws Exception {
        long otherStore = seedStore("S12X" + (System.nanoTime() % 100_000));
        long otherTable = seedTable(otherStore, "X-01", 1);
        var crossTable = open(otherTable, "k-" + SEQ.incrementAndGet(), 1, cashierToken, null, null);
        assertThat(crossTable.getStatus()).isEqualTo(403);

        long tableId = seedTable("P-C02", 1);
        JsonNode order = okOpen(tableId, "k-" + SEQ.incrementAndGet(), 1);
        long orderId = order.get("id").asLong();
        jdbcTemplate.update("UPDATE biz_order SET store_id = ? WHERE id = ?", otherStore, orderId);
        var crossOrder = get0("/api/pos/order/" + orderId, cashierToken, null, null);
        assertThat(crossOrder.getStatus()).isEqualTo(403);

        var missing = get0("/api/pos/order/999999999", cashierToken, null, null);
        assertThat(missing.getStatus()).isEqualTo(404);
    }

    // ------------------------------------------------------------------ 辅助

    private List<Map<String, Object>> items() {
        return List.of(item(1, null));
    }

    private Map<String, Object> item(int quantity, String remark) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("dishId", dishId);
        line.put("skuId", skuId);
        line.put("quantity", quantity);
        if (remark != null) {
            line.put("remark", remark);
        }
        return line;
    }

    private JsonNode okOpen(long tableId, String key, int quantity) throws Exception {
        var response = open(tableId, key, quantity, cashierToken, null, null);
        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        return body(response).get("data");
    }

    private org.springframework.mock.web.MockHttpServletResponse open(long tableId, String key, int quantity,
                                                                     String token, Long headerStore,
                                                                     String paramStore) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tableId", tableId);
        payload.put("idempotentKey", key);
        payload.put("items", items().stream().map(line -> {
            Map<String, Object> copy = new LinkedHashMap<>(line);
            copy.put("quantity", quantity);
            return copy;
        }).toList());
        return submitJson("/api/pos/order/open", token, payload, headerStore, paramStore);
    }

    private JsonNode okPost(String path, String token, Map<String, Object> payload) throws Exception {
        var response = submitJson(path, token, payload, null, null);
        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        return body(response).get("data");
    }

    private JsonNode okPatch(String path, String token, Map<String, Object> payload) throws Exception {
        MockHttpServletRequestBuilder request = patch(path)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(payload));
        var response = mockMvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        return body(response).get("data");
    }

    private org.springframework.mock.web.MockHttpServletResponse get0(String path, String token,
                                                                      Long headerStore, String paramStore)
            throws Exception {
        MockHttpServletRequestBuilder request = get(path).header("Authorization", "Bearer " + token);
        if (headerStore != null) {
            request = request.header("X-Store-Id", String.valueOf(headerStore));
        }
        if (paramStore != null) {
            request = request.param("storeId", paramStore);
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private org.springframework.mock.web.MockHttpServletResponse submitJson(String path, String token,
                                                                           Map<String, Object> payload,
                                                                           Long headerStore, String paramStore)
            throws Exception {
        MockHttpServletRequestBuilder request = post(path).header("Authorization", "Bearer " + token);
        if (payload != null) {
            request = request.contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(payload));
        }
        if (headerStore != null) {
            request = request.header("X-Store-Id", String.valueOf(headerStore));
        }
        if (paramStore != null) {
            request = request.param("storeId", paramStore);
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private long seedStore(String code) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id IN (SELECT id FROM store WHERE store_code = ?)",
                code);
        jdbcTemplate.update("DELETE FROM store WHERE store_code = ?", code);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, "
                + "deleted) VALUES (?, 'I12 测试店', '', '', 1, 0, 0)", code);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, code);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        createdStores.add(id);
        return id;
    }

    private void seedDishAndSku(String name, BigDecimal price, int stock) {
        jdbcTemplate.update("INSERT INTO dish (store_id, category_id, dish_name, price, unit, status, sort_no, "
                + "deleted) VALUES (?, 0, ?, ?, '份', 1, 0, 0)", storeId, name, price);
        dishId = jdbcTemplate.queryForObject("SELECT id FROM dish WHERE store_id = ? AND dish_name = ?",
                Long.class, storeId, name);
        jdbcTemplate.update("INSERT INTO dish_sku (store_id, dish_id, sku_name, price_extra, stock, status, "
                + "sort_no, deleted) VALUES (?, ?, '标准', 0.00, ?, 1, 0, 0)", storeId, dishId, stock);
        skuId = jdbcTemplate.queryForObject("SELECT id FROM dish_sku WHERE dish_id = ? AND sku_name = '标准'",
                Long.class, dishId);
        redis.delete(stockKey());
    }

    private long seedTable(String tableNo, int status) {
        return seedTable(storeId, tableNo, status);
    }

    private long seedTable(long store, String tableNo, int status) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ? AND table_no = ?", store, tableNo);
        jdbcTemplate.update("INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) "
                + "VALUES (?, ?, 'I-12 测试区', ?, 4, 0)", store, tableNo, status);
        return jdbcTemplate.queryForObject("SELECT id FROM dining_table WHERE store_id = ? AND table_no = ? "
                + "AND deleted = 0", Long.class, store, tableNo);
    }

    private Credential tokenFor(String role, String templateUsername, String password, String realName)
            throws Exception {
        String username = "p12_" + storeId + "_" + role.toLowerCase() + "_" + (System.nanoTime() % 1000);
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                        + "status, deleted) SELECT ?, password, ?, '', ?, ?, 1, 0 FROM sys_user WHERE username = ?",
                username, realName, role, storeId, templateUsername);
        Long userId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        createdUsers.add(userId);
        return new Credential(username, login(username, password));
    }

    private String hqToken() throws Exception {
        String username = "p12_hq_" + (System.nanoTime() % 1000);
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                        + "status, deleted) SELECT ?, password, 'I12 总部', '', 'HQ_ADMIN', 0, 1, 0 "
                        + "FROM sys_user WHERE username = 'admin'", username);
        Long userId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        createdUsers.add(userId);
        return login(username, "Admin@123");
    }

    private String login(String username, String password) throws Exception {
        String payload = objectMapper.writeValueAsString(Map.of("username", username, "password", password));
        String content = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode data = body(content).get("data");
        assertThat(data).as("登录应成功: %s", content).isNotNull();
        return data.get("token").asText();
    }

    private record Credential(String username, String token) {
    }

    private String stockKey() {
        return "catering:stock:" + storeId + ":" + skuId;
    }

    private int dbStock() {
        return jdbcTemplate.queryForObject("SELECT stock FROM dish_sku WHERE id = ?", Integer.class, skuId);
    }

    private int redisStock() {
        String value = redis.opsForValue().get(stockKey());
        return value == null ? -1 : Integer.parseInt(value);
    }

    private int tableStatus(long tableId) {
        return jdbcTemplate.queryForObject("SELECT status FROM dining_table WHERE id = ?", Integer.class, tableId);
    }

    private int itemStatus(long itemId) {
        return jdbcTemplate.queryForObject("SELECT status FROM order_item WHERE id = ?", Integer.class, itemId);
    }

    private int itemCount(long orderId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM order_item WHERE order_id = ?",
                Integer.class, orderId);
    }

    private String remarkOf(long orderId) {
        return jdbcTemplate.queryForObject("SELECT remark FROM biz_order WHERE id = ?", String.class, orderId);
    }

    private Map<String, Object> latestLog(long orderId) {
        return jdbcTemplate.queryForMap("SELECT * FROM operation_log WHERE store_id = ? AND object_id = ? "
                + "ORDER BY id DESC LIMIT 1", storeId, orderId);
    }

    private JsonNode body(org.springframework.mock.web.MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode body(String json) throws Exception {
        return objectMapper.readTree(json);
    }
}