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
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 后厨制作单契约测试：内容组装（不含已退明细）、打印计数与动作、状态限制、权限与门店口径。
 * 只写测试库，按门店/用户精确清理。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class KdsTicketTest {

    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private long storeId;
    private long tableId;
    private final List<Long> createdUsers = new ArrayList<>();

    @BeforeEach
    void setUp() {
        storeId = seedStore("K21" + (System.nanoTime() % 100_000));
        tableId = seedTable("K01");
    }

    @AfterEach
    void cleanUp() {
        if (storeId > 0) {
            jdbcTemplate.update("DELETE FROM operation_log WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM order_item WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM biz_order WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ?", storeId);
        }
        for (Long userId : createdUsers) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdUsers.clear();
        if (storeId > 0) {
            jdbcTemplate.update("DELETE FROM store WHERE id = ?", storeId);
            storeId = 0;
        }
    }

    @Test
    @DisplayName("制作单内容：门店/桌号/订单号/时间/有效明细/备注齐全，已退明细不出现，printCount=0")
    void ticketContent() throws Exception {
        long orderId = seedOrder(0, "少放辣");
        seedItem(orderId, "宫保鸡丁", "微辣", 2, "不要花生", 0);
        seedItem(orderId, "米饭", "", 1, "", 0);
        seedItem(orderId, "已退菜", "", 1, "", 3);
        String token = login("MANAGER", "manager01", "Store@123");

        var response = mockMvc.perform(get("/api/kds/order/" + orderId + "/ticket")
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse();

        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        JsonNode data = body(response).get("data");
        assertThat(data.get("storeName").asText()).isEqualTo("K21 后厨店");
        assertThat(data.get("tableNo").asText()).isEqualTo("K01");
        assertThat(data.get("orderNo").asText()).isEqualTo(orderNo(orderId));
        assertThat(data.get("createdAt").asText()).isNotBlank();
        assertThat(data.get("printedAt").asText()).isNotBlank();
        assertThat(data.get("remark").asText()).isEqualTo("少放辣");
        assertThat(data.get("printCount").asInt()).isZero();
        assertThat(data.get("items")).hasSize(2);
        JsonNode first = data.get("items").get(0);
        assertThat(first.get("dishName").asText()).isEqualTo("宫保鸡丁");
        assertThat(first.get("skuName").asText()).isEqualTo("微辣");
        assertThat(first.get("quantity").asInt()).isEqualTo(2);
        assertThat(first.get("remark").asText()).isEqualTo("不要花生");
        JsonNode second = data.get("items").get(1);
        assertThat(second.get("skuName").asText()).isEmpty();
    }

    @Test
    @DisplayName("打印日志：首次「打印制作单」，之后「重打制作单」；计数递增并写明细；非法结果 4001")
    void logIncrementsAndActions() throws Exception {
        long orderId = seedOrder(1, "");
        seedItem(orderId, "鱼香肉丝", "大份", 1, "", 1);
        String token = login("MANAGER", "manager01", "Store@123");

        JsonNode first = logTicket(orderId, token, "PRINTED");
        assertThat(first.get("printCount").asInt()).isEqualTo(1);
        assertThat(first.get("action").asText()).isEqualTo("打印制作单");
        assertThat(first.get("printedAt").asText()).isNotBlank();

        JsonNode second = logTicket(orderId, token, "BLOCKED");
        assertThat(second.get("printCount").asInt()).isEqualTo(2);
        assertThat(second.get("action").asText()).isEqualTo("重打制作单");

        var third = mockMvc.perform(post("/api/kds/order/" + orderId + "/ticket/log")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"result\":\"PRINTED\"}"))
                .andReturn().getResponse();
        assertThat(third.getStatus()).isEqualTo(200);
        assertThat(body(third).get("data").get("action").asText()).isEqualTo("重打制作单");

        var ticket = mockMvc.perform(get("/api/kds/order/" + orderId + "/ticket")
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
        assertThat(body(ticket).get("data").get("printCount").asInt()).isEqualTo(3);

        for (String bodyJson : new String[]{"{\"result\":\"OK\"}", "{}"}) {
            var bad = mockMvc.perform(post("/api/kds/order/" + orderId + "/ticket/log")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON).content(bodyJson))
                    .andReturn().getResponse();
            assertThat(bad.getStatus()).isEqualTo(400);
            assertThat(body(bad).get("code").asInt()).isEqualTo(4001);
        }
        assertThat(count("SELECT COUNT(*) FROM operation_log WHERE store_id = ? AND object_id = ? "
                + "AND action IN ('打印制作单','重打制作单')", storeId, orderId)).isEqualTo(3);
    }

    @Test
    @DisplayName("状态限制：待接单/制作中可打印；已出餐/已结账等 4004")
    void statusRestriction() throws Exception {
        String token = login("MANAGER", "manager01", "Store@123");
        long pending = seedOrder(0, "");
        long cooking = seedOrder(1, "");
        for (long okId : new long[]{pending, cooking}) {
            var ok = mockMvc.perform(get("/api/kds/order/" + okId + "/ticket")
                            .header("Authorization", "Bearer " + token))
                    .andReturn().getResponse();
            assertThat(ok.getStatus()).as("订单 %d", okId).isEqualTo(200);
        }
        for (int status : new int[]{2, 3, 4, 5}) {
            long orderId = seedOrder(status, "");
            var ticketResp = mockMvc.perform(get("/api/kds/order/" + orderId + "/ticket")
                            .header("Authorization", "Bearer " + token))
                    .andReturn().getResponse();
            assertThat(ticketResp.getStatus()).as("状态 %d ticket", status).isEqualTo(400);
            assertThat(body(ticketResp).get("code").asInt()).isEqualTo(4004);
            assertThat(body(ticketResp).get("message").asText()).contains("不允许打印制作单");
            var logResp = mockMvc.perform(post("/api/kds/order/" + orderId + "/ticket/log")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"result\":\"PRINTED\"}"))
                    .andReturn().getResponse();
            assertThat(logResp.getStatus()).as("状态 %d log", status).isEqualTo(400);
            assertThat(body(logResp).get("code").asInt()).isEqualTo(4004);
            assertThat(body(logResp).get("message").asText()).contains("不允许打印制作单");
        }
    }

    @Test
    @DisplayName("权限与门店：401 / 收银员 403 / 总部 403 / 跨店 403 / storeId 参数 4001 / 不存在 404")
    void permissionsAndScope() throws Exception {
        long orderId = seedOrder(0, "");
        String manager = login("MANAGER", "manager01", "Store@123");
        String cashier = login("CASHIER", "cashier01", "Cashier@123");
        String hq = login("HQ_ADMIN", "admin", "Admin@123");

        var anonymous = mockMvc.perform(get("/api/kds/order/" + orderId + "/ticket"))
                .andReturn().getResponse();
        assertThat(anonymous.getStatus()).isEqualTo(401);

        for (String token : new String[]{cashier, hq}) {
            var response = mockMvc.perform(get("/api/kds/order/" + orderId + "/ticket")
                            .header("Authorization", "Bearer " + token))
                    .andReturn().getResponse();
            assertThat(response.getStatus()).isEqualTo(403);
        }
        var storeParam = mockMvc.perform(get("/api/kds/order/" + orderId + "/ticket")
                        .header("Authorization", "Bearer " + manager).param("storeId", String.valueOf(storeId)))
                .andReturn().getResponse();
        assertThat(storeParam.getStatus()).isEqualTo(400);
        assertThat(body(storeParam).get("code").asInt()).isEqualTo(4001);

        var missing = mockMvc.perform(get("/api/kds/order/99999999/ticket")
                        .header("Authorization", "Bearer " + manager))
                .andReturn().getResponse();
        assertThat(missing.getStatus()).isEqualTo(404);

        // 另一家门店的订单
        long otherStore = seedStore("K21X" + (System.nanoTime() % 100_000));
        long otherTable = seedOtherTable(otherStore);
        long otherOrder = seedOtherOrder(otherStore, otherTable);
        var cross = mockMvc.perform(get("/api/kds/order/" + otherOrder + "/ticket")
                        .header("Authorization", "Bearer " + manager))
                .andReturn().getResponse();
        assertThat(cross.getStatus()).isEqualTo(403);

        jdbcTemplate.update("DELETE FROM order_item WHERE store_id = ?", otherStore);
        jdbcTemplate.update("DELETE FROM biz_order WHERE store_id = ?", otherStore);
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ?", otherStore);
        jdbcTemplate.update("DELETE FROM store WHERE id = ?", otherStore);
    }

    // ------------------------------------------------------------------ 辅助

    private JsonNode logTicket(long orderId, String token, String result) throws Exception {
        var response = mockMvc.perform(post("/api/kds/order/" + orderId + "/ticket/log")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("result", result))))
                .andReturn().getResponse();
        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        return body(response).get("data");
    }

    private String login(String role, String templateUsername, String password) throws Exception {
        String username = "k21_" + storeId + "_" + role.toLowerCase() + "_" + (System.nanoTime() % 10_000);
        long targetStore = "HQ_ADMIN".equals(role) ? 0L : storeId;
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                        + "status, deleted) SELECT ?, password, ?, '', ?, ?, 1, 0 FROM sys_user WHERE username = ?",
                username, "K21 " + role, role, targetStore, templateUsername);
        Long userId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        createdUsers.add(userId);
        String payload = objectMapper.writeValueAsString(Map.of("username", username, "password", password));
        String content = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body(content).get("data")).as("登录应成功: %s", content).isNotNull();
        return body(content).get("data").get("token").asText();
    }

    private long seedStore(String code) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id IN (SELECT id FROM store WHERE store_code = ?)",
                code);
        jdbcTemplate.update("DELETE FROM store WHERE store_code = ?", code);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, "
                + "deleted) VALUES (?, 'K21 后厨店', '', '', 1, 0, 0)", code);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, code);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        return id;
    }

    private long seedTable(String tableNo) {
        jdbcTemplate.update("INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) "
                + "VALUES (?, ?, 'K-21 后厨区', 2, 4, 0)", storeId, tableNo);
        return jdbcTemplate.queryForObject("SELECT id FROM dining_table WHERE store_id = ? AND table_no = ? "
                + "AND deleted = 0", Long.class, storeId, tableNo);
    }

    private long seedOrder(int status, String remark) {
        String orderNo = storeCodeOf(storeId) + LocalDate.now().format(DAY)
                + String.format("%04d", SEQ.incrementAndGet());
        jdbcTemplate.update("INSERT INTO biz_order (order_no, store_id, table_id, table_no, source, status, "
                        + "guest_count, total_amount, discount_amount, pay_amount, remark, idempotent_key, "
                        + "created_at, updated_at, deleted) VALUES (?, ?, ?, 'K01', 1, ?, 1, 18.00, 0.00, 18.00, ?, ?, "
                        + "NOW(), NOW(), 0)",
                orderNo, storeId, tableId, status, remark == null ? "" : remark, "k21-" + orderNo);
        return jdbcTemplate.queryForObject("SELECT id FROM biz_order WHERE order_no = ?", Long.class, orderNo);
    }

    private void seedItem(long orderId, String dishName, String skuName, int qty, String remark, int status) {
        BigDecimal price = new BigDecimal("12.00");
        jdbcTemplate.update("INSERT INTO order_item (store_id, order_id, order_no, dish_id, dish_name, sku_id, "
                        + "sku_name, price, quantity, amount, remark, status, created_at, updated_at, deleted) "
                        + "VALUES (?, ?, ?, 0, ?, 0, ?, ?, ?, ?, ?, ?, NOW(), NOW(), 0)",
                storeId, orderId, orderNo(orderId), dishName, skuName,
                price, qty, price.multiply(BigDecimal.valueOf(qty)), remark, status);
    }

    private long seedOtherTable(long otherStore) {
        jdbcTemplate.update("INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) "
                + "VALUES (?, 'K02', 'K-21 后厨区', 2, 4, 0)", otherStore);
        return jdbcTemplate.queryForObject("SELECT id FROM dining_table WHERE store_id = ? AND table_no = 'K02'",
                Long.class, otherStore);
    }

    private long seedOtherOrder(long otherStore, long otherTable) {
        String orderNo = storeCodeOf(otherStore) + LocalDate.now().format(DAY) + "9999";
        jdbcTemplate.update("INSERT INTO biz_order (order_no, store_id, table_id, table_no, source, status, "
                        + "guest_count, total_amount, discount_amount, pay_amount, remark, idempotent_key, "
                        + "created_at, updated_at, deleted) VALUES (?, ?, ?, 'K02', 1, 0, 1, 12.00, 0.00, 12.00, '', "
                        + "?, NOW(), NOW(), 0)",
                orderNo, otherStore, otherTable, "k21-other-" + orderNo);
        return jdbcTemplate.queryForObject("SELECT id FROM biz_order WHERE order_no = ?", Long.class, orderNo);
    }

    private String storeCodeOf(long sid) {
        return jdbcTemplate.queryForObject("SELECT store_code FROM store WHERE id = ?", String.class, sid);
    }

    private String orderNo(long orderId) {
        return jdbcTemplate.queryForObject("SELECT order_no FROM biz_order WHERE id = ?", String.class, orderId);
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
}
