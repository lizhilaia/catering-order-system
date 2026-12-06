package com.catering;

import com.catering.common.OrderStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * KDS 增量拉取契约测试（I-10）。
 *
 * <h3>锁住的语义</h3>
 * <ul>
 *   <li><b>10 秒回退窗口</b>：{@code updated_at} 落在 {@code [since - 10s, since)} 的订单必须被返回——
 *       这是「事务先写 updated_at、后提交」那段边界的补漏，用例里的时间点都是绝对秒，不靠时序；</li>
 *   <li>边界 {@code >=}（恰好等于 {@code since - 10s} 的行也返回），同一秒多条不漏；</li>
 *   <li><b>全部状态 0–5</b> 都返回（断网期间被结账 / 取消 / 退款的单也要能表达，终态由前端移除）；</li>
 *   <li>同一 {@code since} 重复拉取结果集完全相同（前端按订单号 upsert 吸收重复，第二次「值变化数」为 0 由浏览器证据断言）；</li>
 *   <li>超 200 条返回 {@code hasMore=true} 且恰好 200 条（不静默截断）；</li>
 *   <li>权限与参数口径与 I-09 一致：401 / 403（总部、收银员）/ 4001（带 storeId 参数或头、since 缺失或非法）。</li>
 * </ul>
 *
 * <p>订单与明细全部用 SQL 铺，不依赖 Redis；每个用例自建门店（store_code 带纳秒），
 * {@link #cleanUp()} 按门店精确清理，只写测试库 {@code catering_order_test_iso}。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class KdsIncrementalTest {

    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
    private static final DateTimeFormatter DB_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final AtomicInteger ORDER_SEQ = new AtomicInteger();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private long storeId;
    private String storeCode;
    private String managerToken;
    private final List<Long> createdStores = new ArrayList<>();
    private final List<Long> createdUsers = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        storeCode = "S10" + (System.nanoTime() % 100_000);
        storeId = seedStore(storeCode);
        managerToken = managerTokenFor(storeId);
    }

    @AfterEach
    void cleanUp() {
        List<Long> stores = new ArrayList<>(createdStores);
        stores.add(storeId);
        for (Long id : stores) {
            jdbcTemplate.update("DELETE FROM order_item WHERE store_id = ?", id);
            jdbcTemplate.update("DELETE FROM biz_order WHERE store_id = ?", id);
            jdbcTemplate.update("DELETE FROM operation_log WHERE store_id = ?", id);
            jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ?", id);
            jdbcTemplate.update("DELETE FROM store WHERE id = ?", id);
        }
        for (Long userId : createdUsers) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
    }

    // ------------------------------------------------------------------ 1. 回退窗口与边界

    @Test
    @DisplayName("回退窗口生效：updated_at 在 [since-10s, since) 的订单被返回，早于窗口的不返回；恰好 -10s 也返回（>= 边界）")
    void lookbackWindowCoversRowsJustBeforeSince() throws Exception {
        long tableId = seedTable(storeId, "T10A", 2);
        long since = secondAlignedNow();

        String atMinus5 = seedOrder(tableId, "T10A", 0, timeBefore(since, 5));
        String atMinus9 = seedOrder(tableId, "T10A", 0, timeBefore(since, 9));
        String atMinus10 = seedOrder(tableId, "T10A", 0, timeBefore(since, 10));
        String atMinus11 = seedOrder(tableId, "T10A", 0, timeBefore(since, 11));
        String atMinus60 = seedOrder(tableId, "T10A", 0, timeBefore(since, 60));

        JsonNode data = incremental(managerToken, since);

        List<String> orderNos = orderNosOf(data);
        assertThat(orderNos).as("窗口内与恰好边界的三张必须补齐")
                .contains(atMinus5, atMinus9, atMinus10);
        assertThat(orderNos).as("窗口外的一张都不能带出").doesNotContain(atMinus11, atMinus60);
        assertThat(data.get("hasMore").asBoolean()).isFalse();
        assertThat(data.get("serverTime").asLong() % 1000L).as("游标取整到秒").isZero();
    }

    @Test
    @DisplayName("返回全部状态 0–5：断网期间被结账 / 取消 / 退款的单也在结果里，标签取后端枚举")
    void returnsAllStatusesIncludingTerminal() throws Exception {
        long tableId = seedTable(storeId, "T10B", 2);
        long since = secondAlignedNow();
        LocalDateTime changedAt = timeBefore(since, 5);

        String pending = seedOrder(tableId, "T10B", OrderStatus.PENDING.getCode(), changedAt);
        seedItem(pending, "宫保鸡丁", "中辣", "12.00", 1, "12.00");
        String cooking = seedOrder(tableId, "T10B", OrderStatus.COOKING.getCode(), changedAt);
        String ready = seedOrder(tableId, "T10B", OrderStatus.READY.getCode(), changedAt);
        String settled = seedOrder(tableId, "T10B", OrderStatus.SETTLED.getCode(), changedAt);
        String cancelled = seedOrder(tableId, "T10B", OrderStatus.CANCELLED.getCode(), changedAt);
        String refunded = seedOrder(tableId, "T10B", OrderStatus.REFUNDED.getCode(), changedAt);

        JsonNode orders = incremental(managerToken, since).get("orders");
        assertThat(orders).hasSize(6);
        List<String> orderNos = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        orders.forEach(node -> {
            orderNos.add(node.get("orderNo").asText());
            labels.add(node.get("statusLabel").asText());
        });
        assertThat(orderNos).contains(pending, cooking, ready, settled, cancelled, refunded);
        assertThat(labels).containsExactlyInAnyOrder("待接单", "制作中", "已出餐", "已结账", "已取消", "已退款");
        // 明细随卡片返回（操作按钮需要 id，明细是下单快照）
        JsonNode first = orders.get(0);
        assertThat(first.get("items").isArray()).isTrue();
        assertThat(first.get("items")).hasSize(1);
        assertThat(first.get("items").get(0).get("dishName").asText()).isEqualTo("宫保鸡丁");
    }

    @Test
    @DisplayName("同一 since 连续拉两次：结果集完全相同（重复由订单号 upsert 吸收；前端『值变化数』第二次为 0 见浏览器证据）")
    void sameSinceIsIdempotent() throws Exception {
        long tableId = seedTable(storeId, "T10C", 2);
        long since = secondAlignedNow();
        seedOrder(tableId, "T10C", 0, timeBefore(since, 3));
        seedOrder(tableId, "T10C", 1, timeBefore(since, 6));

        JsonNode first = incremental(managerToken, since);
        JsonNode second = incremental(managerToken, since);

        assertThat(orderNosOf(second)).isEqualTo(orderNosOf(first));
        assertThat(second.get("orders").size()).isEqualTo(first.get("orders").size());
    }

    @Test
    @DisplayName("排序 updated_at ASC：最旧的变更先补，同秒按 id 升序")
    void ordersAreSortedByUpdatedAtAsc() throws Exception {
        long tableId = seedTable(storeId, "T10D", 2);
        long since = secondAlignedNow();
        String older = seedOrder(tableId, "T10D", 0, timeBefore(since, 8));
        String newer = seedOrder(tableId, "T10D", 0, timeBefore(since, 2));

        List<String> orderNos = orderNosOf(incremental(managerToken, since));
        assertThat(orderNos.indexOf(older)).isLessThan(orderNos.indexOf(newer));
    }

    // ------------------------------------------------------------------ 2. 门店隔离与上限

    @Test
    @DisplayName("只返回本店变更：他店同时刻更新的单不出现")
    void onlyOwnStoreRows() throws Exception {
        long tableId = seedTable(storeId, "T10E", 2);
        long since = secondAlignedNow();
        String own = seedOrder(tableId, "T10E", 0, timeBefore(since, 5));

        long otherStore = seedStore("S10X" + (System.nanoTime() % 100_000));
        long otherTable = seedTable(otherStore, "B10", 2);
        String other = seedOrder(otherTable, "B10", 0, timeBefore(since, 5), otherStore);

        List<String> orderNos = orderNosOf(incremental(managerToken, since));
        assertThat(orderNos).contains(own).doesNotContain(other);
    }

    @Test
    @DisplayName("超限不静默截断：命中 201 条时 hasMore=true 且恰好返回 200 条")
    void limitReturnsHasMoreInsteadOfSilentTruncation() throws Exception {
        long tableId = seedTable(storeId, "T10F", 2);
        long since = secondAlignedNow();
        LocalDateTime changedAt = timeBefore(since, 5);
        seedOrders(tableId, "T10F", 201, changedAt);

        JsonNode data = incremental(managerToken, since);
        assertThat(data.get("hasMore").asBoolean()).as("超限必须给出可断言的标记").isTrue();
        assertThat(data.get("orders")).hasSize(200);
    }

    // ------------------------------------------------------------------ 3. 参数与权限

    @Test
    @DisplayName("since 缺失 / 非数字 / 非正数 / 超前太多：一律 400 + 4001，message 指向 since")
    void sinceValidation() throws Exception {
        for (String query : new String[]{"", "?since=abc", "?since=0", "?since=-1",
                "?since=" + (System.currentTimeMillis() + 10 * 60 * 1000L)}) {
            var response = mockMvc.perform(get("/api/kds/order/incremental" + query)
                            .header("Authorization", "Bearer " + managerToken))
                    .andReturn().getResponse();
            assertThat(response.getStatus()).as("query=%s", query).isEqualTo(400);
            JsonNode body = body(response);
            assertThat(body.get("code").asInt()).as("query=%s", query).isEqualTo(4001);
            assertThat(body.get("message").asText()).contains("since");
        }
    }

    @Test
    @DisplayName("带 storeId 参数或 X-Store-Id 头：一律 4001（门店只从令牌取）")
    void storeIdParameterAndHeaderRejected() throws Exception {
        long since = secondAlignedNow();

        var byParam = mockMvc.perform(get("/api/kds/order/incremental?since=" + since + "&storeId=" + storeId)
                        .header("Authorization", "Bearer " + managerToken))
                .andReturn().getResponse();
        assertThat(byParam.getStatus()).isEqualTo(400);
        assertThat(body(byParam).get("code").asInt()).isEqualTo(4001);

        var byHeader = mockMvc.perform(get("/api/kds/order/incremental?since=" + since)
                        .header("Authorization", "Bearer " + managerToken)
                        .header("X-Store-Id", String.valueOf(storeId)))
                .andReturn().getResponse();
        assertThat(byHeader.getStatus()).isEqualTo(400);
        assertThat(body(byHeader).get("code").asInt()).isEqualTo(4001);
    }

    @Test
    @DisplayName("权限：无令牌 401；收银员 403；总部 403 且 message 说明用门店账号；店长 200")
    void permissionLevels() throws Exception {
        long since = secondAlignedNow();

        assertThat(mockMvc.perform(get("/api/kds/order/incremental?since=" + since))
                .andReturn().getResponse().getStatus()).isEqualTo(401);

        String cashier = login("cashier01", "Cashier@123");
        assertThat(mockMvc.perform(get("/api/kds/order/incremental?since=" + since)
                        .header("Authorization", "Bearer " + cashier))
                .andReturn().getResponse().getStatus()).isEqualTo(403);

        String hq = login("admin", "Admin@123");
        var hqResponse = mockMvc.perform(get("/api/kds/order/incremental?since=" + since)
                        .header("Authorization", "Bearer " + hq))
                .andReturn().getResponse();
        assertThat(hqResponse.getStatus()).isEqualTo(403);
        assertThat(body(hqResponse).get("message").asText()).contains("总部");

        assertThat(mockMvc.perform(get("/api/kds/order/incremental?since=" + since)
                        .header("Authorization", "Bearer " + managerToken))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("无变更时返回空列表且 hasMore=false，serverTime 为秒对齐的服务端时间")
    void emptyWhenNothingChanged() throws Exception {
        long before = System.currentTimeMillis();
        JsonNode data = incremental(managerToken, secondAlignedNow());
        long serverTime = data.get("serverTime").asLong();

        assertThat(data.get("orders")).isEmpty();
        assertThat(data.get("hasMore").asBoolean()).isFalse();
        assertThat(serverTime % 1000L).isZero();
        assertThat(serverTime).isBetween(before - 1000L, System.currentTimeMillis() + 1000L);
    }

    // ------------------------------------------------------------------ 辅助

    /** 当前时间向下取整到秒：与 DATETIME 列精度一致，用作 since / 造数的基准。 */
    private long secondAlignedNow() {
        return (System.currentTimeMillis() / 1000L) * 1000L;
    }

    private LocalDateTime timeBefore(long epochMillis, int secondsBefore) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis - secondsBefore * 1000L),
                ZoneId.systemDefault());
    }

    private JsonNode incremental(String token, long since) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/kds/order/incremental?since=" + since);
        if (token != null) {
            request = request.header("Authorization", "Bearer " + token);
        }
        JsonNode body = body(mockMvc.perform(request).andReturn().getResponse());
        assertThat(body.get("code").asInt()).as("增量接口应成功: %s", body).isZero();
        return body.get("data");
    }

    private List<String> orderNosOf(JsonNode data) {
        List<String> orderNos = new ArrayList<>();
        data.get("orders").forEach(node -> orderNos.add(node.get("orderNo").asText()));
        return orderNos;
    }

    private long seedStore(String code) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id IN (SELECT id FROM store WHERE store_code = ?)",
                code);
        jdbcTemplate.update("DELETE FROM store WHERE store_code = ?", code);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, "
                + "deleted) VALUES (?, 'I10 测试店', '', '', 1, 0, 0)", code);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, code);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        createdStores.add(id);
        return id;
    }

    private long seedTable(long store, String tableNo, int status) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ? AND table_no = ?", store, tableNo);
        jdbcTemplate.update("INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) "
                + "VALUES (?, ?, '后厨区', ?, 4, 0)", store, tableNo, status);
        return jdbcTemplate.queryForObject("SELECT id FROM dining_table WHERE store_id = ? AND table_no = ? "
                + "AND deleted = 0", Long.class, store, tableNo);
    }

    private String seedOrder(long tableId, String tableNo, int status, LocalDateTime updatedAt) {
        return seedOrder(tableId, tableNo, status, updatedAt, storeId);
    }

    /**
     * 直接铺一行订单：{@code created_at} 取「updated_at 前 30 分钟」，
     * {@code updated_at} 由调用方给定（回退窗口与边界都靠它，必须是绝对时间）。
     */
    private String seedOrder(long tableId, String tableNo, int status, LocalDateTime updatedAt, long orderStoreId) {
        String code = storeCodeOf(orderStoreId);
        String orderNo = code + updatedAt.format(DAY) + String.format("%04d", ORDER_SEQ.incrementAndGet());
        LocalDateTime createdAt = updatedAt.minusMinutes(30);
        LocalDateTime acceptedAt = status >= OrderStatus.COOKING.getCode() ? createdAt.plusMinutes(2) : null;
        LocalDateTime readyAt = status >= OrderStatus.READY.getCode() && status != OrderStatus.CANCELLED.getCode()
                ? createdAt.plusMinutes(10) : null;
        jdbcTemplate.update("INSERT INTO biz_order (order_no, store_id, table_id, table_no, source, status, "
                        + "guest_count, total_amount, discount_amount, pay_amount, remark, idempotent_key, "
                        + "accepted_at, ready_at, settled_at, created_at, updated_at, deleted) "
                        + "VALUES (?, ?, ?, ?, 1, ?, 2, 12.00, 0.00, 12.00, '', ?, ?, ?, ?, ?, ?, 0)",
                orderNo, orderStoreId, tableId, tableNo, status, "k10-" + orderNo,
                text(acceptedAt), text(readyAt), null, text(createdAt), text(updatedAt));
        return orderNo;
    }

    /** 批量铺单（上限用例）：同一 updated_at、同一桌台，走 batchUpdate。 */
    private void seedOrders(long tableId, String tableNo, int count, LocalDateTime updatedAt) {
        List<Object[]> batch = new ArrayList<>();
        LocalDateTime createdAt = updatedAt.minusMinutes(30);
        for (int i = 0; i < count; i++) {
            String orderNo = storeCode + updatedAt.format(DAY) + String.format("%04d", ORDER_SEQ.incrementAndGet());
            batch.add(new Object[]{orderNo, storeId, tableId, tableNo, "k10-" + orderNo,
                    text(createdAt), text(updatedAt)});
        }
        jdbcTemplate.batchUpdate("INSERT INTO biz_order (order_no, store_id, table_id, table_no, source, status, "
                + "guest_count, total_amount, discount_amount, pay_amount, remark, idempotent_key, "
                + "created_at, updated_at, deleted) "
                + "VALUES (?, ?, ?, ?, 1, 0, 2, 12.00, 0.00, 12.00, '', ?, ?, ?, 0)", batch);
    }

    private void seedItem(String orderNo, String dishName, String skuName, String price, int quantity,
                          String amount) {
        Map<String, Object> order = jdbcTemplate.queryForMap(
                "SELECT id, store_id FROM biz_order WHERE order_no = ?", orderNo);
        jdbcTemplate.update("INSERT INTO order_item (store_id, order_id, order_no, dish_id, dish_name, sku_id, "
                        + "sku_name, price, quantity, amount, remark, status, created_at, updated_at, deleted) "
                        + "VALUES (?, ?, ?, 1, ?, 0, ?, ?, ?, ?, '', 0, NOW(), NOW(), 0)",
                order.get("store_id"), order.get("id"), orderNo, dishName, skuName, price, quantity, amount);
    }

    private String storeCodeOf(long store) {
        return jdbcTemplate.queryForObject("SELECT store_code FROM store WHERE id = ?", String.class, store);
    }

    private static String text(LocalDateTime value) {
        return value == null ? null : value.format(DB_TIME);
    }

    /** 为指定门店造一个店长账号：口令哈希从 manager01 复制，测试库里不出现任何明文口令。 */
    private String managerTokenFor(long store) throws Exception {
        String username = "m10_" + store + "_" + (System.nanoTime() % 1000);
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                + "status, deleted) SELECT ?, password, 'I10 店长', '', 'MANAGER', ?, 1, 0 FROM sys_user "
                + "WHERE username = 'manager01'", username, store);
        Long userId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        createdUsers.add(userId);
        return login(username, "Store@123");
    }

    private String login(String username, String password) throws Exception {
        String payload = objectMapper.writeValueAsString(Map.of("username", username, "password", password));
        String content = mockMvc.perform(post("/api/auth/login")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(payload))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode data = body(content).get("data");
        assertThat(data).as("登录应成功: %s", content).isNotNull();
        return data.get("token").asText();
    }

    private JsonNode body(org.springframework.mock.web.MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode body(String json) throws Exception {
        return objectMapper.readTree(json);
    }
}