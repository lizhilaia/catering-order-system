package com.catering;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 模拟支付回调契约测试：签名校验、时间戳窗口、状态机、幂等、权限口径（公开但只认签名）。
 * <p>
 * 只写测试库 {@code catering_order_test_iso}，每个用例自建门店/桌台/订单/支付单，{@link #cleanUp()} 精确清理。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PaymentCallbackTest {

    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Value("${payment.callback-secret}")
    private String callbackSecret;

    private long storeId;
    private String storeCode;
    private long tableId;

    @BeforeEach
    void setUp() {
        storeCode = "T21" + (System.nanoTime() % 100_000);
        storeId = seedStore(storeCode);
        tableId = seedTable("T01", 3);
    }

    @AfterEach
    void cleanUp() {
        if (storeId <= 0) {
            return;
        }
        jdbcTemplate.update("DELETE FROM payment_record WHERE store_id = ?", storeId);
        jdbcTemplate.update("DELETE FROM order_item WHERE store_id = ?", storeId);
        jdbcTemplate.update("DELETE FROM operation_log WHERE store_id = ?", storeId);
        jdbcTemplate.update("DELETE FROM biz_order WHERE store_id = ?", storeId);
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ?", storeId);
        jdbcTemplate.update("DELETE FROM store WHERE id = ?", storeId);
        storeId = 0;
    }

    // ------------------------------------------------------------------ 正常回调

    @Test
    @DisplayName("签名正确：支付单 0→1、订单 2→3、桌台 3→4，写一条系统操作日志")
    void validCallbackSettlesOrder() throws Exception {
        long orderId = seedOrder(2);
        String orderNo = orderNo(orderId);
        String payNo = seedPayment(orderId, orderNo, 1, 0);
        long ts = System.currentTimeMillis();

        var response = callback(payNo, ts, sign(payNo, ts));

        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        JsonNode data = body(response).get("data");
        assertThat(data.get("payNo").asText()).isEqualTo(payNo);
        assertThat(data.get("orderNo").asText()).isEqualTo(orderNo);
        assertThat(data.get("paymentStatus").asInt()).isEqualTo(1);
        assertThat(data.get("paymentStatusLabel").asText()).isEqualTo("已支付");
        assertThat(data.get("paidAt").isNull()).isFalse();

        assertThat(paymentStatus(payNo)).isEqualTo(1);
        assertThat(orderStatus(orderId)).isEqualTo(3);
        assertThat(jdbcTemplate.queryForObject("SELECT settled_at FROM biz_order WHERE id = ?",
                Object.class, orderId)).isNotNull();
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM dining_table WHERE id = ?",
                Integer.class, tableId)).isEqualTo(4);
        Map<String, Object> log = jdbcTemplate.queryForMap(
                "SELECT * FROM operation_log WHERE store_id = ? AND object_id = ? AND action = ? ORDER BY id DESC LIMIT 1",
                storeId, orderId, "模拟支付回调");
        assertThat(log.get("username")).isEqualTo("支付回调（模拟）");
        assertThat(((Number) log.get("user_id")).longValue()).isZero();
        assertThat((String) log.get("detail")).contains(orderNo).contains(payNo);
    }

    @Test
    @DisplayName("重复回调幂等：两次都 200，支付单与订单不重复推进、日志只有一条")
    void replayCallbackIsIdempotent() throws Exception {
        long orderId = seedOrder(2);
        String payNo = seedPayment(orderId, orderNo(orderId), 1, 0);
        long ts = System.currentTimeMillis();
        String sig = sign(payNo, ts);

        var first = callback(payNo, ts, sig);
        var second = callback(payNo, ts, sig);

        assertThat(first.getStatus()).isEqualTo(200);
        assertThat(second.getStatus()).isEqualTo(200);
        assertThat(body(second).get("data").get("paymentStatus").asInt()).isEqualTo(1);
        assertThat(paymentStatus(payNo)).isEqualTo(1);
        assertThat(orderStatus(orderId)).isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM operation_log WHERE store_id = ? AND object_id = ? "
                + "AND action = '模拟支付回调'", storeId, orderId)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM payment_record WHERE order_id = ? AND status = 1", orderId))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("订单已结账但旧模拟支付单仍待支付：回调 200 并关闭旧单，不重复改单、不写日志")
    void settledOrderWithPendingPaymentClosesPayment() throws Exception {
        long orderId = seedOrder(3);
        String payNo = seedPayment(orderId, orderNo(orderId), 1, 0);
        // 若订单已结算，桌台通常已是 4；保持 3 也能走幂等分支
        long ts = System.currentTimeMillis();

        var response = callback(payNo, ts, sign(payNo, ts));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(body(response).get("data").get("paymentStatus").asInt()).isEqualTo(2);
        assertThat(paymentStatus(payNo)).isEqualTo(2);
        assertThat(orderStatus(orderId)).isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM operation_log WHERE store_id = ? AND action = '模拟支付回调'",
                storeId)).isZero();
    }

    // ------------------------------------------------------------------ 签名与参数

    @Test
    @DisplayName("签名错误 403，支付单与订单状态都不变")
    void invalidSignatureRejected() throws Exception {
        long orderId = seedOrder(2);
        String payNo = seedPayment(orderId, orderNo(orderId), 1, 0);
        long ts = System.currentTimeMillis();

        var response = callback(payNo, ts, sign(payNo, ts) + "x");

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(body(response).get("code").asInt()).isEqualTo(403);
        assertThat(body(response).get("message").asText()).isEqualTo("支付回调签名校验失败");
        assertThat(paymentStatus(payNo)).isZero();
        assertThat(orderStatus(orderId)).isEqualTo(2);
    }

    @Test
    @DisplayName("时间戳超出 300 秒窗口：即使签名正确也 4001")
    void expiredTimestampRejected() throws Exception {
        long orderId = seedOrder(2);
        String payNo = seedPayment(orderId, orderNo(orderId), 1, 0);
        long old = System.currentTimeMillis() - 301_000L;

        var response = callback(payNo, old, sign(payNo, old));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(body(response).get("code").asInt()).isEqualTo(4001);
        assertThat(body(response).get("message").asText()).isEqualTo("回调时间戳已过期");
        assertThat(paymentStatus(payNo)).isZero();
    }

    @Test
    @DisplayName("参数缺失 4001；未知支付单 404")
    void missingParamsAndUnknownPayment() throws Exception {
        long ts = System.currentTimeMillis();
        var noSign = callbackRaw("{\"payNo\":\"PAY-X\",\"timestamp\":" + ts + "}");
        assertThat(noSign.getStatus()).isEqualTo(400);
        assertThat(body(noSign).get("code").asInt()).isEqualTo(4001);

        var unknown = callback("PAY-NOT-EXIST", ts, sign("PAY-NOT-EXIST", ts));
        assertThat(unknown.getStatus()).isEqualTo(404);
        assertThat(body(unknown).get("message").asText()).isEqualTo("支付单不存在");
    }

    // ------------------------------------------------------------------ 状态机

    @Test
    @DisplayName("支付单已关闭：4004，不允许复活")
    void closedPaymentRejected() throws Exception {
        long orderId = seedOrder(2);
        String payNo = seedPayment(orderId, orderNo(orderId), 1, 2);
        long ts = System.currentTimeMillis();

        var response = callback(payNo, ts, sign(payNo, ts));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(body(response).get("code").asInt()).isEqualTo(4004);
        assertThat(body(response).get("message").asText()).contains("已关闭");
        assertThat(paymentStatus(payNo)).isEqualTo(2);
        assertThat(orderStatus(orderId)).isEqualTo(2);
    }

    @Test
    @DisplayName("订单未出餐（待接单/制作中）：4004，支付单保持待支付")
    void orderNotReadyRejected() throws Exception {
        for (int status : new int[]{0, 1}) {
            long orderId = seedOrder(status);
            String payNo = seedPayment(orderId, orderNo(orderId), 1, 0);
            long ts = System.currentTimeMillis();
            var response = callback(payNo, ts, sign(payNo, ts));
            assertThat(response.getStatus()).as("订单状态 %d", status).isEqualTo(400);
            assertThat(body(response).get("code").asInt()).isEqualTo(4004);
            assertThat(body(response).get("message").asText()).contains("不允许支付");
            assertThat(paymentStatus(payNo)).isZero();
            assertThat(orderStatus(orderId)).isEqualTo(status);
        }
    }

    @Test
    @DisplayName("现金已结算的订单再用旧待支付模拟单回调：200 且旧单关闭")
    void paidCashOrderKeepsSettled() throws Exception {
        long orderId = seedOrder(3);
        String payNo = seedPayment(orderId, orderNo(orderId), 1, 0);
        long ts = System.currentTimeMillis();

        var response = callback(payNo, ts, sign(payNo, ts));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(body(response).get("data").get("paymentStatus").asInt()).isEqualTo(2);
        assertThat(orderStatus(orderId)).isEqualTo(3);
    }

    // ------------------------------------------------------------------ 辅助

    private org.springframework.mock.web.MockHttpServletResponse callback(String payNo, long ts, String sign)
            throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("payNo", payNo);
        payload.put("timestamp", ts);
        payload.put("sign", sign);
        return callbackRaw(objectMapper.writeValueAsString(payload));
    }

    private org.springframework.mock.web.MockHttpServletResponse callbackRaw(String json) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/pay/callback/mock")
                .contentType(MediaType.APPLICATION_JSON).content(json);
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private String sign(String payNo, long timestamp) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(callbackSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] digest = mac.doFinal((payNo + "|" + timestamp).getBytes(StandardCharsets.UTF_8));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    }

    private long seedStore(String code) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id IN (SELECT id FROM store WHERE store_code = ?)",
                code);
        jdbcTemplate.update("DELETE FROM store WHERE store_code = ?", code);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, "
                + "deleted) VALUES (?, 'I21 回调店', '', '', 1, 0, 0)", code);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, code);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        return id;
    }

    private long seedTable(String tableNo, int status) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ? AND table_no = ?", storeId, tableNo);
        jdbcTemplate.update("INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) "
                + "VALUES (?, ?, 'I-21 回调区', ?, 4, 0)", storeId, tableNo, status);
        return jdbcTemplate.queryForObject("SELECT id FROM dining_table WHERE store_id = ? AND table_no = ? "
                + "AND deleted = 0", Long.class, storeId, tableNo);
    }

    private long seedOrder(int status) {
        String orderNo = storeCode + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        jdbcTemplate.update("INSERT INTO biz_order (order_no, store_id, table_id, table_no, source, status, "
                        + "guest_count, total_amount, discount_amount, pay_amount, remark, idempotent_key, "
                        + "created_at, updated_at, deleted) VALUES (?, ?, ?, 'T01', 2, ?, 1, 30.00, 0.00, 30.00, '', "
                        + "?, NOW(), NOW(), 0)",
                orderNo, storeId, tableId, status, "cb-" + orderNo);
        return jdbcTemplate.queryForObject("SELECT id FROM biz_order WHERE order_no = ?", Long.class, orderNo);
    }

    private String seedPayment(long orderId, String orderNo, int method, int status) {
        String payNo = "PAYCB" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO payment_record (pay_no, store_id, order_id, order_no, method, amount, "
                        + "status, operator_id, paid_at, created_at, updated_at, deleted) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, 0, NULL, NOW(), NOW(), 0)",
                payNo, storeId, orderId, orderNo, method, new BigDecimal("30.00"), status);
        return payNo;
    }

    private String orderNo(long orderId) {
        return jdbcTemplate.queryForObject("SELECT order_no FROM biz_order WHERE id = ?", String.class, orderId);
    }

    private int paymentStatus(String payNo) {
        return jdbcTemplate.queryForObject("SELECT status FROM payment_record WHERE pay_no = ?",
                Integer.class, payNo);
    }

    private int orderStatus(long orderId) {
        return jdbcTemplate.queryForObject("SELECT status FROM biz_order WHERE id = ?", Integer.class, orderId);
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }

    private JsonNode body(org.springframework.mock.web.MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }
}
