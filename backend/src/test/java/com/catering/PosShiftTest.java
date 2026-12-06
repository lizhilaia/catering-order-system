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
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * I-14 交班对账契约测试。
 *
 * <p>覆盖：开班唯一进行中班次、交班汇总与支付记录核对一致、无班次交班 4004、
 * 权限与门店口径（401 / 总部 403 / storeId 4001 / 总部+storeId 4001 / 他店 403）、
 * 打印交班报表写日志且不产生支付/退款记录。
 * 只写测试库 {@code catering_order_test_iso}（REDIS_DB=1），{@code @AfterEach} 精确清理。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PosShiftTest {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private long storeId;
    private String cashierToken;
    private String cashier2Token;
    private String hqToken;
    private long cashierId;
    private final List<Long> createdStores = new ArrayList<>();
    private final List<Long> createdUsers = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        String code = "S14S" + (System.nanoTime() % 100_000);
        storeId = seedStore(code, "I-14 交班测试店");
        Credential cashier = tokenFor("CASHIER", "cashier01", "Cashier@123", "I14 收银员甲");
        cashierToken = cashier.token();
        cashierId = cashier.id();
        cashier2Token = tokenFor("CASHIER", "cashier01", "Cashier@123", "I14 收银员乙").token();
        hqToken = hqToken();
    }

    @AfterEach
    void tearDown() {
        for (Long store : createdStores) {
            jdbcTemplate.update("DELETE FROM refund_item WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM refund_record WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM shift_record WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM operation_log WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM payment_record WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM order_item WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM biz_order WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM store WHERE id = ?", store);
        }
        for (Long user : createdUsers) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", user);
        }
        createdStores.clear();
        createdUsers.clear();
    }

    @Test
    @DisplayName("开班：status=0、shiftNo 非空、生成一条进行中班次")
    void openShiftCreatesOpenShift() throws Exception {
        JsonNode data = okOpen(cashierToken);
        assertThat(data.get("status").asInt()).isZero();
        assertThat(data.get("shiftNo").asText()).startsWith("SF");
        assertThat(openCount(cashierId)).isEqualTo(1);
    }

    @Test
    @DisplayName("同一收银员重复开班：4004「当前已有进行中的班次」")
    void openTwiceRejected() throws Exception {
        okOpen(cashierToken);
        var second = open(cashierToken);
        assertThat(second.getStatus()).isEqualTo(400);
        JsonNode body = body(second);
        assertThat(body.get("code").asInt()).isEqualTo(4004);
        assertThat(body.get("message").asText()).contains("当前已有进行中的班次");
        assertThat(openCount(cashierId)).isEqualTo(1);
    }

    @Test
    @DisplayName("不同收银员可以各自开班（互不影响）")
    void anotherCashierCanOpen() throws Exception {
        okOpen(cashierToken);
        JsonNode second = okOpen(cashier2Token);
        assertThat(second.get("status").asInt()).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM shift_record WHERE store_id = ? "
                + "AND status = 0", Integer.class, storeId)).isEqualTo(2);
    }

    @Test
    @DisplayName("交班汇总与支付/退款记录一致：现金 30、线上 30、退款 5、优惠 3、订单 2，matched=true")
    void closeSummarizesAndMatchesPayments() throws Exception {
        JsonNode opened = okOpen(cashierToken);
        long shiftId = opened.get("id").asLong();
        long tableId = seedTable("S14A01", 4);
        long orderA = seedOrder(tableId, orderNo(), 3, "30.00", "3.00", "27.00", true);
        long orderB = seedOrder(tableId, orderNo(), 3, "30.00", "0.00", "30.00", true);
        seedPayment(orderA, 3, 1, "30.00", cashierId);
        seedPayment(orderB, 1, 1, "20.00", cashierId);
        seedPayment(orderB, 4, 1, "10.00", cashierId);
        seedRefund(orderA, "5.00", 1);

        var response = submitJson("/api/pos/shift/close", cashierToken, null, null, null);
        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode data = body(response).get("data");
        JsonNode shift = data.get("shift");
        assertThat(shift.get("status").asInt()).isEqualTo(1);
        assertThat(shift.get("endTime").isNull()).isFalse();
        assertThat(new BigDecimal(shift.get("cashAmount").asText())).isEqualByComparingTo("30.00");
        assertThat(new BigDecimal(shift.get("onlineAmount").asText())).isEqualByComparingTo("30.00");
        assertThat(new BigDecimal(shift.get("refundAmount").asText())).isEqualByComparingTo("5.00");
        assertThat(new BigDecimal(shift.get("discountAmount").asText())).isEqualByComparingTo("3.00");
        assertThat(shift.get("orderCount").asInt()).isEqualTo(2);

        JsonNode check = data.get("check");
        assertThat(check.get("matched").asBoolean()).isTrue();
        assertThat(new BigDecimal(check.get("realtimeCashAmount").asText())).isEqualByComparingTo("30.00");
        assertThat(new BigDecimal(check.get("realtimeOnlineAmount").asText())).isEqualByComparingTo("30.00");
        assertThat(new BigDecimal(check.get("realtimeRefundAmount").asText())).isEqualByComparingTo("5.00");
        assertThat(check.get("realtimeOrderCount").asInt()).isEqualTo(2);

        Map<String, Object> row = shiftRow(shiftId);
        assertThat(((Number) row.get("status")).intValue()).isEqualTo(1);
        assertThat(row.get("end_time")).isNotNull();
        assertThat((BigDecimal) row.get("cash_amount")).isEqualByComparingTo("30.00");
        assertThat((BigDecimal) row.get("online_amount")).isEqualByComparingTo("30.00");
        assertThat((BigDecimal) row.get("refund_amount")).isEqualByComparingTo("5.00");
        assertThat((BigDecimal) row.get("discount_amount")).isEqualByComparingTo("3.00");
        assertThat(((Number) row.get("order_count")).intValue()).isEqualTo(2);
        assertThat(latestShiftLog(shiftId).get("action")).isEqualTo("交班");
    }

    @Test
    @DisplayName("没有进行中班次时交班：4004「没有进行中的班次」")
    void closeWithoutOpenRejected() throws Exception {
        var response = submitJson("/api/pos/shift/close", cashierToken, null, null, null);
        assertThat(response.getStatus()).isEqualTo(400);
        JsonNode body = body(response);
        assertThat(body.get("code").asInt()).isEqualTo(4004);
        assertThat(body.get("message").asText()).contains("没有进行中的班次");
    }

    @Test
    @DisplayName("交班后再次交班：4004（已无进行中班次）")
    void closeTwiceRejected() throws Exception {
        okOpen(cashierToken);
        var first = submitJson("/api/pos/shift/close", cashierToken, null, null, null);
        assertThat(first.getStatus()).isEqualTo(200);
        var second = submitJson("/api/pos/shift/close", cashierToken, null, null, null);
        assertThat(second.getStatus()).isEqualTo(400);
        assertThat(body(second).get("code").asInt()).isEqualTo(4004);
    }

    @Test
    @DisplayName("权限与门店：401 / 总部 403 / storeId 参数与头 4001 / 总部+storeId 4001 / 他店班次 403")
    void permissionsAndStoreScope() throws Exception {
        var anonymous = post("/api/pos/shift/open");
        assertThat(mockMvc.perform(anonymous).andReturn().getResponse().getStatus()).isEqualTo(401);

        var hq = submitJson("/api/pos/shift/open", hqToken, null, null, null);
        assertThat(hq.getStatus()).isEqualTo(403);

        var hqStore = submitJson("/api/pos/shift/open", hqToken, null, null, String.valueOf(storeId));
        assertThat(hqStore.getStatus()).isEqualTo(400);
        assertThat(body(hqStore).get("code").asInt()).isEqualTo(4001);

        var param = submitJson("/api/pos/shift/open", cashierToken, null, null, String.valueOf(storeId));
        assertThat(body(param).get("code").asInt()).isEqualTo(4001);
        var header = submitJson("/api/pos/shift/open", cashierToken, null, storeId, null);
        assertThat(body(header).get("code").asInt()).isEqualTo(4001);

        long otherStore = seedStore("S14SX" + (System.nanoTime() % 100_000), "I-14 他店交班");
        long otherCashier = seedUser(otherStore, "CASHIER", "I14 他店收银员");
        long otherShift = seedShift(otherStore, otherCashier);
        var cross = getJson("/api/pos/shift/" + otherShift, cashierToken);
        assertThat(cross.getStatus()).isEqualTo(403);
    }

    @Test
    @DisplayName("打印交班报表：写日志、不产生支付/退款记录；非法结果 4001")
    void printLogWritesOperationLog() throws Exception {
        JsonNode opened = okOpen(cashierToken);
        long shiftId = opened.get("id").asLong();
        int payments = count("payment_record");
        int refunds = count("refund_record");

        var response = submitJson("/api/pos/shift/" + shiftId + "/print-log", cashierToken,
                objectMapper.writeValueAsString(Map.of("result", "PRINTED")), null, null);
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(latestShiftLog(shiftId).get("action")).isEqualTo("打印交班报表");
        assertThat(String.valueOf(latestShiftLog(shiftId).get("detail"))).contains("PRINTED");
        assertThat(count("payment_record")).isEqualTo(payments);
        assertThat(count("refund_record")).isEqualTo(refunds);

        var invalid = submitJson("/api/pos/shift/" + shiftId + "/print-log", cashierToken,
                objectMapper.writeValueAsString(Map.of("result", "FOO")), null, null);
        assertThat(invalid.getStatus()).isEqualTo(400);
        assertThat(body(invalid).get("code").asInt()).isEqualTo(4001);
    }

    // ---------------------------------------------------------------- helper

    private JsonNode okOpen(String token) throws Exception {
        var response = open(token);
        JsonNode body = body(response);
        assertThat(response.getStatus()).as("开班应成功: %s", body).isEqualTo(200);
        return body.get("data");
    }

    private org.springframework.mock.web.MockHttpServletResponse open(String token) throws Exception {
        return submitJson("/api/pos/shift/open", token, null, null, null);
    }

    private org.springframework.mock.web.MockHttpServletResponse getJson(String path, String token) throws Exception {
        MockHttpServletRequestBuilder request = get(path);
        if (token != null) {
            request = request.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private org.springframework.mock.web.MockHttpServletResponse submitJson(String path, String token, String payload,
                                                                           Long headerStore, String paramStore)
            throws Exception {
        MockHttpServletRequestBuilder request = post(path).contentType(MediaType.APPLICATION_JSON);
        if (payload != null) {
            request = request.content(payload);
        }
        if (token != null) {
            request = request.header("Authorization", "Bearer " + token);
        }
        if (headerStore != null) {
            request = request.header("X-Store-Id", String.valueOf(headerStore));
        }
        if (paramStore != null) {
            request = request.param("storeId", paramStore);
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private JsonNode body(org.springframework.mock.web.MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private String orderNo() {
        return "S14S" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
    }

    private long seedStore(String code, String name) {
        jdbcTemplate.update("DELETE FROM store WHERE store_code = ?", code);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, "
                + "deleted) VALUES (?, ?, '示例市示例区示例路 1 号', '0551-00000001', 1, 0, 0)", code, name);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, code);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        createdStores.add(id);
        return id;
    }

    private long seedTable(String tableNo, int status) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ? AND table_no = ?", storeId, tableNo);
        jdbcTemplate.update("INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) "
                + "VALUES (?, ?, 'I-14 交班区', ?, 4, 0)", storeId, tableNo, status);
        return jdbcTemplate.queryForObject("SELECT id FROM dining_table WHERE store_id = ? AND table_no = ? "
                + "AND deleted = 0", Long.class, storeId, tableNo);
    }

    private long seedOrder(long tableId, String orderNo, int status, String total, String discount,
                           String pay, boolean settled) {
        String tableNo = jdbcTemplate.queryForObject("SELECT table_no FROM dining_table WHERE id = ?",
                String.class, tableId);
        java.sql.Timestamp now = java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().withNano(0));
        jdbcTemplate.update("INSERT INTO biz_order (order_no, store_id, table_id, table_no, source, status, "
                        + "guest_count, total_amount, discount_amount, pay_amount, remark, idempotent_key, "
                        + "created_at, updated_at, settled_at, deleted) "
                        + "VALUES (?, ?, ?, ?, 2, ?, 1, ?, ?, ?, '', ?, DATE_SUB(?, INTERVAL 30 MINUTE), ?, ?, 0)",
                orderNo, storeId, tableId, tableNo, status, new BigDecimal(total),
                new BigDecimal(discount), new BigDecimal(pay), "p14s-" + orderNo, now, now,
                settled ? now : null);
        return jdbcTemplate.queryForObject("SELECT id FROM biz_order WHERE order_no = ?", Long.class, orderNo);
    }

    private void seedPayment(long orderId, int method, int status, String amount, long operatorId) {
        String payNo = "P14S" + System.nanoTime() + SEQ.incrementAndGet();
        String orderNo = jdbcTemplate.queryForObject("SELECT order_no FROM biz_order WHERE id = ?",
                String.class, orderId);
        jdbcTemplate.update("INSERT INTO payment_record (pay_no, store_id, order_id, order_no, method, amount, "
                        + "status, operator_id, paid_at, created_at, updated_at, deleted) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), NOW(), 0)",
                payNo, storeId, orderId, orderNo, method, new BigDecimal(amount), status, operatorId,
                status == 1 ? java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().withNano(0)) : null);
    }

    private void seedRefund(long orderId, String amount, int auditStatus) {
        String orderNo = jdbcTemplate.queryForObject("SELECT order_no FROM biz_order WHERE id = ?",
                String.class, orderId);
        java.sql.Timestamp now = java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().withNano(0));
        jdbcTemplate.update("INSERT INTO refund_record (refund_no, store_id, order_id, order_no, payment_id, "
                        + "refund_type, amount, reason, audit_status, apply_user_id, audit_user_id, audit_at, "
                        + "audit_remark, created_at, updated_at, deleted) "
                        + "VALUES (?, ?, ?, ?, 0, 1, ?, '测试', ?, ?, ?, ?, '', ?, ?, 0)",
                "R14S" + System.nanoTime() + SEQ.incrementAndGet(), storeId, orderId, orderNo,
                new BigDecimal(amount), auditStatus, cashierId, cashierId, now, now, now);
    }

    private long seedUser(long ownerStoreId, String role, String realName) {
        String username = "p14s_" + (System.nanoTime() % 100000);
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                        + "status, deleted) SELECT ?, password, ?, '', ?, ?, 1, 0 FROM sys_user WHERE username = ?",
                username, realName, role, ownerStoreId, "cashier01");
        Long userId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        createdUsers.add(userId);
        return userId;
    }

    private long seedShift(long ownerStoreId, long ownerCashierId) {
        String shiftNo = "SFS" + System.nanoTime() + SEQ.incrementAndGet();
        jdbcTemplate.update("INSERT INTO shift_record (shift_no, store_id, cashier_id, start_time, cash_amount, "
                        + "online_amount, refund_amount, discount_amount, order_count, status, created_at, updated_at, "
                        + "deleted) VALUES (?, ?, ?, NOW(), 0, 0, 0, 0, 0, 0, NOW(), NOW(), 0)",
                shiftNo, ownerStoreId, ownerCashierId);
        return jdbcTemplate.queryForObject("SELECT id FROM shift_record WHERE shift_no = ?", Long.class, shiftNo);
    }

    private Credential tokenFor(String role, String templateUsername, String password, String realName)
            throws Exception {
        String username = "p14s_" + role.toLowerCase() + "_" + (System.nanoTime() % 100000);
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                        + "status, deleted) SELECT ?, password, ?, '', ?, ?, 1, 0 FROM sys_user WHERE username = ?",
                username, realName, role, storeId, templateUsername);
        Long userId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        createdUsers.add(userId);
        return new Credential(userId, login(username, password));
    }

    private String hqToken() throws Exception {
        String username = "p14s_hq_" + (System.nanoTime() % 100000);
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                + "status, deleted) SELECT ?, password, 'I14 总部', '', 'HQ_ADMIN', 0, 1, 0 "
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
        JsonNode data = objectMapper.readTree(content).get("data");
        assertThat(data).as("登录应成功: %s", content).isNotNull();
        return data.get("token").asText();
    }

    private int openCount(long ownerCashierId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM shift_record WHERE store_id = ? "
                + "AND cashier_id = ? AND status = 0", Integer.class, storeId, ownerCashierId);
    }

    private Map<String, Object> shiftRow(long shiftId) {
        return jdbcTemplate.queryForMap("SELECT * FROM shift_record WHERE id = ?", shiftId);
    }

    private Map<String, Object> latestShiftLog(long shiftId) {
        return jdbcTemplate.queryForMap("SELECT * FROM operation_log WHERE object_type = 'shift_record' "
                + "AND object_id = ? ORDER BY id DESC LIMIT 1", shiftId);
    }

    private int count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private record Credential(long id, String token) {
    }
}