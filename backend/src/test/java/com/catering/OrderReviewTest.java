package com.catering;

import com.catering.security.QrSignUtil;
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
 * 订单评价契约测试：仅结账可评、三重校验、1-5 星与 500 字上限、一单一条、后台列表与门店隔离。
 * 只写测试库，按门店/用户/模板精确清理。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OrderReviewTest {

    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private QrSignUtil qrSignUtil;

    private long storeId;
    private String storeCode;
    private long tableA;
    private long tableB;
    private final List<Long> createdUsers = new ArrayList<>();

    @BeforeEach
    void setUp() {
        storeCode = "RV" + (System.nanoTime() % 100_000);
        storeId = seedStore(storeCode);
        tableA = seedTable("A01");
        tableB = seedTable("A02");
    }

    @AfterEach
    void cleanUp() {
        if (storeId > 0) {
            jdbcTemplate.update("DELETE FROM order_review WHERE store_id = ?", storeId);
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

    // ------------------------------------------------------------------ 顾客端

    @Test
    @DisplayName("已结账订单可评价：落库字段完整、返回评价、状态接口变为已评价、写操作日志")
    void settledOrderCanBeReviewed() throws Exception {
        long orderId = seedOrder(tableA, 3);
        String orderNo = orderNo(orderId);
        String token = guestToken(tableA);

        JsonNode before = body(getJson("/api/customer/order/" + orderNo + "/review", token));
        assertThat(before.get("data").get("reviewed").asBoolean()).isFalse();

        var response = submitReview(orderNo, token, 5, "  味道很好，上菜快  ");

        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        JsonNode data = body(response).get("data");
        assertThat(data.get("orderNo").asText()).isEqualTo(orderNo);
        assertThat(data.get("rating").asInt()).isEqualTo(5);
        assertThat(data.get("content").asText()).isEqualTo("味道很好，上菜快");
        assertThat(data.get("createdAt").isNull()).isFalse();

        Map<String, Object> row = jdbcTemplate.queryForMap("SELECT * FROM order_review WHERE order_id = ?", orderId);
        assertThat(((Number) row.get("store_id")).longValue()).isEqualTo(storeId);
        assertThat(((Number) row.get("table_id")).longValue()).isEqualTo(tableA);
        assertThat(row.get("table_no")).isEqualTo("A01");
        assertThat(((Number) row.get("rating")).intValue()).isEqualTo(5);
        assertThat(row.get("content")).isEqualTo("味道很好，上菜快");

        JsonNode after = body(getJson("/api/customer/order/" + orderNo + "/review", token));
        assertThat(after.get("data").get("reviewed").asBoolean()).isTrue();
        assertThat(after.get("data").get("rating").asInt()).isEqualTo(5);

        assertThat(count("SELECT COUNT(*) FROM operation_log WHERE store_id = ? AND action = 'ORDER_REVIEW' "
                + "AND object_type = 'order_review'", storeId)).isEqualTo(1);
    }

    @Test
    @DisplayName("非结账状态不可评价：已出餐/待接单/已取消/已退款一律 4004")
    void nonSettledOrdersAreRejected() throws Exception {
        String token = guestToken(tableA);
        for (int status : new int[]{0, 1, 2, 4, 5}) {
            long orderId = seedOrder(tableA, status);
            var response = submitReview(orderNo(orderId), token, 4, "测试");
            assertThat(response.getStatus()).as("订单状态 %d", status).isEqualTo(400);
            assertThat(body(response).get("code").asInt()).isEqualTo(4004);
            assertThat(body(response).get("message").asText()).contains("结账后才能评价");
            assertThat(count("SELECT COUNT(*) FROM order_review WHERE order_id = ?", orderId)).isZero();
        }
    }

    @Test
    @DisplayName("评分 1-5、内容 500 字上限；重复提交 4001「该订单已评价」")
    void validationAndDuplicate() throws Exception {
        long orderId = seedOrder(tableA, 3);
        String orderNo = orderNo(orderId);
        String token = guestToken(tableA);

        for (int rating : new int[]{0, 6}) {
            var bad = submitReview(orderNo, token, rating, "x");
            assertThat(bad.getStatus()).as("评分 %d", rating).isEqualTo(400);
            assertThat(body(bad).get("code").asInt()).isEqualTo(4001);
        }
        var tooLong = submitReview(orderNo, token, 5, "字".repeat(501));
        assertThat(tooLong.getStatus()).isEqualTo(400);
        assertThat(body(tooLong).get("code").asInt()).isEqualTo(4001);

        var ok = submitReview(orderNo, token, 4, "");
        assertThat(ok.getStatus()).isEqualTo(200);
        assertThat(body(ok).get("data").get("content").asText()).isEmpty();

        var duplicate = submitReview(orderNo, token, 3, "再评一次");
        assertThat(duplicate.getStatus()).isEqualTo(400);
        assertThat(body(duplicate).get("code").asInt()).isEqualTo(4001);
        assertThat(body(duplicate).get("message").asText()).isEqualTo("该订单已评价");
        assertThat(count("SELECT COUNT(*) FROM order_review WHERE order_id = ?", orderId)).isEqualTo(1);
    }

    @Test
    @DisplayName("三重校验：别桌/别店订单号评价与查询统一 4001「订单不存在」；员工令牌 403")
    void ownershipAndScope() throws Exception {
        long orderId = seedOrder(tableA, 3);
        String orderNo = orderNo(orderId);
        String tokenA = guestToken(tableA);
        String tokenB = guestToken(tableB);

        var otherTable = submitReview(orderNo, tokenB, 5, "不是我的单");
        assertThat(otherTable.getStatus()).isEqualTo(400);
        assertThat(body(otherTable).get("code").asInt()).isEqualTo(4001);
        assertThat(body(otherTable).get("message").asText()).isEqualTo("订单不存在");

        var otherTableStatus = mockMvc.perform(get("/api/customer/order/" + orderNo + "/review")
                        .header("Authorization", "Bearer " + tokenB))
                .andReturn().getResponse();
        assertThat(otherTableStatus.getStatus()).isEqualTo(400);
        assertThat(body(otherTableStatus).get("message").asText()).isEqualTo("订单不存在");

        var unknown = submitReview("NOPE-" + System.nanoTime(), tokenA, 5, "");
        assertThat(unknown.getStatus()).isEqualTo(400);
        assertThat(body(unknown).get("code").asInt()).isEqualTo(4001);

        var employee = mockMvc.perform(post("/api/customer/order/" + orderNo + "/review")
                        .header("Authorization", "Bearer " + loginAs("HQ_ADMIN", "admin", "Admin@123")))
                .andReturn().getResponse();
        assertThat(employee.getStatus()).isEqualTo(403);
        assertThat(count("SELECT COUNT(*) FROM order_review WHERE order_id = ?", orderId)).isZero();
    }

    // ------------------------------------------------------------------ 后台

    @Test
    @DisplayName("后台评价列表：店长仅本店；按评分筛选与日期过滤；分页上限与参数校验")
    void adminListFiltersAndScope() throws Exception {
        String token = guestToken(tableA);
        long order1 = seedOrder(tableA, 3);
        long order2 = seedOrder(tableB, 3);
        assertThat(submitReview(orderNo(order1), token, 5, "五星好评").getStatus()).isEqualTo(200);
        assertThat(submitReview(orderNo(order2), guestToken(tableB), 3, "一般").getStatus()).isEqualTo(200);

        String managerToken = loginAs("MANAGER", "manager01", "Store@123");
        String today = LocalDate.now().format(DateTimeFormatter.ISO_DATE);

        var list = mockMvc.perform(get("/api/admin/reviews")
                        .header("Authorization", "Bearer " + managerToken)
                        .param("dateFrom", today).param("dateTo", today)
                        .param("pageNum", "1").param("pageSize", "20"))
                .andReturn().getResponse();
        assertThat(list.getStatus()).as(body(list).toString()).isEqualTo(200);
        JsonNode data = body(list).get("data");
        assertThat(data.get("total").asLong()).isEqualTo(2);
        assertThat(data.get("list").get(0).get("orderNo").asText()).isIn(orderNo(order1), orderNo(order2));
        assertThat(data.get("list").get(0).get("rating").isInt()).isTrue();

        var rating5 = mockMvc.perform(get("/api/admin/reviews")
                        .header("Authorization", "Bearer " + managerToken)
                        .param("rating", "5").param("pageSize", "20"))
                .andReturn().getResponse();
        assertThat(rating5.getStatus()).isEqualTo(200);
        assertThat(body(rating5).get("data").get("total").asLong()).isEqualTo(1);
        assertThat(body(rating5).get("data").get("list").get(0).get("content").asText()).isEqualTo("五星好评");

        var crossStore = mockMvc.perform(get("/api/admin/reviews")
                        .header("Authorization", "Bearer " + managerToken).param("storeId", "1"))
                .andReturn().getResponse();
        assertThat(crossStore.getStatus()).isEqualTo(403);

        // 评价管理由店长负责：收银员（仅 order:view，无 review:view）403；
        // 总部管理员虽持有 admin:*，但后台菜单/路由对 HQ_ADMIN 隐藏（见 frontend menus.ts hiddenForRoles）。
        String cashierToken = loginAs("CASHIER", "cashier01", "Cashier@123");
        var cashierList = mockMvc.perform(get("/api/admin/reviews")
                        .header("Authorization", "Bearer " + cashierToken))
                .andReturn().getResponse();
        assertThat(cashierList.getStatus()).isEqualTo(403);
        assertThat(body(cashierList).get("code").asInt()).isEqualTo(403);

        String hqToken = loginAs("HQ_ADMIN", "admin", "Admin@123");
        var hqMissing = mockMvc.perform(get("/api/admin/reviews")
                        .header("Authorization", "Bearer " + hqToken))
                .andReturn().getResponse();
        assertThat(hqMissing.getStatus()).isEqualTo(400);
        assertThat(body(hqMissing).get("code").asInt()).isEqualTo(4001);

        var hqOk = mockMvc.perform(get("/api/admin/reviews")
                        .header("Authorization", "Bearer " + hqToken).param("storeId", String.valueOf(storeId)))
                .andReturn().getResponse();
        assertThat(hqOk.getStatus()).isEqualTo(200);
        assertThat(body(hqOk).get("data").get("total").asLong()).isEqualTo(2);

        for (String[] bad : new String[][]{
                {"rating", "0"}, {"rating", "6"}, {"pageSize", "101"}, {"pageNum", "0"},
                {"dateFrom", "2026-12-31", "dateTo", "2026-01-01"}}) {
            MockHttpServletRequestBuilder req = get("/api/admin/reviews")
                    .header("Authorization", "Bearer " + managerToken);
            for (int i = 0; i < bad.length; i += 2) {
                req = req.param(bad[i], bad[i + 1]);
            }
            var response = mockMvc.perform(req).andReturn().getResponse();
            assertThat(response.getStatus()).as("参数 %s", String.join("=", bad)).isEqualTo(400);
            assertThat(body(response).get("code").asInt()).isEqualTo(4001);
        }
    }

    // ------------------------------------------------------------------ 辅助

    private org.springframework.mock.web.MockHttpServletResponse submitReview(String orderNo, String token,
                                                                             int rating, String content)
            throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("rating", rating);
        payload.put("content", content);
        return mockMvc.perform(post("/api/customer/order/" + orderNo + "/review")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andReturn().getResponse();
    }

    private org.springframework.mock.web.MockHttpServletResponse getJson(String path, String token) throws Exception {
        return mockMvc.perform(get(path).header("Authorization", "Bearer " + token)).andReturn().getResponse();
    }

    private String guestToken(long tableId) throws Exception {
        String payload = objectMapper.writeValueAsString(
                Map.of("storeId", storeId, "tableId", tableId, "sig", qrSignUtil.sign(storeId, tableId)));
        var response = mockMvc.perform(post("/api/customer/guest-token")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andReturn().getResponse();
        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        return body(response).get("data").get("token").asText();
    }

    private String loginAs(String role, String templateUsername, String password) throws Exception {
        String username = "rv_" + storeId + "_" + role.toLowerCase() + "_" + (System.nanoTime() % 10_000);
        long targetStore = "HQ_ADMIN".equals(role) ? 0L : storeId;
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                        + "status, deleted) SELECT ?, password, ?, '', ?, ?, 1, 0 FROM sys_user WHERE username = ?",
                username, "I21 " + role, role, targetStore, templateUsername);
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
                + "deleted) VALUES (?, 'I21 评价店', '', '', 1, 0, 0)", code);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, code);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        return id;
    }

    private long seedTable(String tableNo) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ? AND table_no = ?", storeId, tableNo);
        jdbcTemplate.update("INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) "
                + "VALUES (?, ?, 'I-21 评价区', 2, 4, 0)", storeId, tableNo);
        return jdbcTemplate.queryForObject("SELECT id FROM dining_table WHERE store_id = ? AND table_no = ? "
                + "AND deleted = 0", Long.class, storeId, tableNo);
    }

    private long seedOrder(long tableId, int status) {
        String orderNo = storeCode + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        String tableNo = jdbcTemplate.queryForObject("SELECT table_no FROM dining_table WHERE id = ?",
                String.class, tableId);
        jdbcTemplate.update("INSERT INTO biz_order (order_no, store_id, table_id, table_no, source, status, "
                        + "guest_count, total_amount, discount_amount, pay_amount, remark, idempotent_key, "
                        + "created_at, updated_at, deleted) VALUES (?, ?, ?, ?, 1, ?, 1, 20.00, 0.00, 20.00, '', "
                        + "?, NOW(), NOW(), 0)",
                orderNo, storeId, tableId, tableNo, status, "rv-" + orderNo);
        return jdbcTemplate.queryForObject("SELECT id FROM biz_order WHERE order_no = ?", Long.class, orderNo);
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
