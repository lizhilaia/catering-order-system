package com.catering;

import com.catering.common.DiningTableStatus;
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
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * POS 桌台总览与开台 / 清台契约测试（I-11）。
 *
 * <h3>锁住的语义</h3>
 * <ul>
 *   <li>列表只返回本店桌台；金额只算 status 0/1/2 的 {@code pay_amount}，3/4/5 与 deleted=1 不计；</li>
 *   <li>开台只允许 0→1、清台只允许 4→0；非允许状态一律 4002，message 带当前标签；</li>
 *   <li>清台额外要求该桌没有未结账订单；有单时即便状态是 4 也 4002；</li>
 *   <li>成功动作写 operation_log：action 开台/清台、object_type dining_table、操作人、服务人员、时间；</li>
 *   <li>权限与门店口径：401 / 总部 403 / 带 storeId 参数或头 4001（三个接口都测）；</li>
 *   <li>请求体夹带 status 不生效——不存在任何改状态入参。</li>
 * </ul>
 *
 * <p>并发实现是「SELECT ... FOR UPDATE 锁桌台行 → 判定 → 普通 UPDATE」；
 * 本类用串行请求验证语义，锁的并发行为由 M-02 的实测与代码评审保证（不把 EXISTS 塞进 UPDATE）。
 *
 * <p>只写测试库 {@code catering_order_test_iso}；每个用例自建门店与账号，{@link #cleanUp()} 精确清理。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PosTableTest {

    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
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
    private String managerName;
    private String cashierToken;
    private String cashierName;
    private final List<Long> createdStores = new ArrayList<>();
    private final List<Long> createdUsers = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        storeCode = "S11" + (System.nanoTime() % 100_000);
        storeId = seedStore(storeCode);
        Credential manager = tokenFor("MANAGER", "manager01", "Store@123", "I11 店长");
        managerToken = manager.token();
        managerName = manager.username();
        Credential cashier = tokenFor("CASHIER", "cashier01", "Cashier@123", "I11 收银员");
        cashierToken = cashier.token();
        cashierName = cashier.username();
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

    // ------------------------------------------------------------------ 1. 列表与金额

    @Test
    @DisplayName("列表只返回本店桌台，按区域、桌号升序；他店桌台不出现")
    void listReturnsOwnStoreTablesSorted() throws Exception {
        seedTable(storeId, "B-02", "B 区", DiningTableStatus.IDLE.getCode());
        seedTable(storeId, "A-02", "A 区", DiningTableStatus.IDLE.getCode());
        seedTable(storeId, "A-01", "A 区", DiningTableStatus.OPENED.getCode());

        long otherStore = seedStore("S11X" + (System.nanoTime() % 100_000));
        seedTable(otherStore, "X-01", "X 区", DiningTableStatus.IDLE.getCode());

        JsonNode data = list(cashierToken);
        List<String> tableNos = new ArrayList<>();
        data.forEach(node -> tableNos.add(node.get("tableNo").asText()));
        assertThat(tableNos).containsExactly("A-01", "A-02", "B-02");
        assertThat(data.get(0).get("statusLabel").asText()).isEqualTo("已开台");
        assertThat(data.get(0).get("statusColor").asText()).isEqualTo("blue");
    }

    @Test
    @DisplayName("金额只合计未结账订单的 pay_amount：0/1/2 计入，3/4/5 与 deleted=1 不计；无单桌 0.00")
    void amountSumsOnlyUnsettledPayAmount() throws Exception {
        long tableId = seedTable(storeId, "T-A", "金额区", DiningTableStatus.ORDERED.getCode());
        long emptyTable = seedTable(storeId, "T-B", "金额区", DiningTableStatus.IDLE.getCode());

        seedOrder(tableId, "T-A", 0, "10.50", 0);
        seedOrder(tableId, "T-A", 1, "20.00", 0);
        seedOrder(tableId, "T-A", 2, "5.25", 0);
        seedOrder(tableId, "T-A", 3, "99.00", 0);
        seedOrder(tableId, "T-A", 4, "88.00", 0);
        seedOrder(tableId, "T-A", 5, "77.00", 0);
        seedOrder(tableId, "T-A", 0, "66.00", 1);

        JsonNode data = list(cashierToken);
        assertThat(amountOf(data, "T-A")).isEqualByComparingTo(new BigDecimal("35.75"));
        assertThat(amountOf(data, "T-B")).isEqualByComparingTo(new BigDecimal("0.00"));
    }

    // ------------------------------------------------------------------ 2. 开台

    @Test
    @DisplayName("开台 0→1：返回已开台，DB=1；operation_log 记操作人、服务人员、桌号与 0→1")
    void openIdleTableWritesStatusAndLog() throws Exception {
        long tableId = seedTable(storeId, "T-OPEN", "开台区", DiningTableStatus.IDLE.getCode());

        JsonNode data = open(cashierToken, tableId);
        assertThat(data.get("status").asInt()).isEqualTo(DiningTableStatus.OPENED.getCode());
        assertThat(data.get("statusLabel").asText()).isEqualTo("已开台");
        assertThat(data.get("amount").decimalValue()).isEqualByComparingTo(new BigDecimal("0.00"));
        assertThat(tableStatus(tableId)).isEqualTo(DiningTableStatus.OPENED.getCode());

        Map<String, Object> log = latestLog(tableId, "开台");
        assertThat(log.get("object_type")).isEqualTo("dining_table");
        assertThat(log.get("username")).isEqualTo(cashierName);
        String detail = String.valueOf(log.get("detail"));
        assertThat(detail).contains("桌台 T-OPEN", "0→1", "服务人员=I11 收银员");
        assertThat(log.get("created_at")).isNotNull();
    }

    @Test
    @DisplayName("非空闲开台（1/2/3/4）一律 4002，message 带当前标签与「不允许开台」，DB 不变")
    void openRejectsNonIdleStatuses() throws Exception {
        for (DiningTableStatus status : List.of(DiningTableStatus.OPENED, DiningTableStatus.ORDERED,
                DiningTableStatus.PENDING_PAYMENT, DiningTableStatus.PENDING_CLEAN)) {
            long tableId = seedTable(storeId, "T-" + status.getCode(), "拒绝区", status.getCode());
            var response = action("/api/pos/table/open", cashierToken, tableId, null);
            assertThat(response.getStatus()).isEqualTo(400);
            JsonNode body = body(response);
            assertThat(body.get("code").asInt()).isEqualTo(4002);
            assertThat(body.get("message").asText())
                    .contains("「" + status.getLabel() + "」", "不允许开台")
                    .doesNotContain("不允许清台");
            assertThat(body.get("data").isNull()).isTrue();
            assertThat(tableStatus(tableId)).isEqualTo(status.getCode());
        }
    }

    // ------------------------------------------------------------------ 3. 清台

    @Test
    @DisplayName("清台 4→0：返回空闲，DB=0；operation_log 记清台与服务人员")
    void clearPendingCleanTableWritesStatusAndLog() throws Exception {
        long tableId = seedTable(storeId, "T-CLEAR", "清台区", DiningTableStatus.PENDING_CLEAN.getCode());

        JsonNode data = clear(managerToken, tableId);
        assertThat(data.get("status").asInt()).isEqualTo(DiningTableStatus.IDLE.getCode());
        assertThat(data.get("statusLabel").asText()).isEqualTo("空闲");
        assertThat(tableStatus(tableId)).isEqualTo(DiningTableStatus.IDLE.getCode());

        Map<String, Object> log = latestLog(tableId, "清台");
        assertThat(log.get("object_type")).isEqualTo("dining_table");
        assertThat(log.get("username")).isEqualTo(managerName);
        assertThat(String.valueOf(log.get("detail")))
                .contains("桌台 T-CLEAR", "4→0", "服务人员=I11 店长");
        assertThat(log.get("created_at")).isNotNull();
    }

    @Test
    @DisplayName("非待清台清台（0/1/2/3）一律 4002，message 带当前标签与「不允许清台」")
    void clearRejectsNonPendingCleanStatuses() throws Exception {
        for (DiningTableStatus status : List.of(DiningTableStatus.IDLE, DiningTableStatus.OPENED,
                DiningTableStatus.ORDERED, DiningTableStatus.PENDING_PAYMENT)) {
            long tableId = seedTable(storeId, "C-" + status.getCode(), "清台拒绝区", status.getCode());
            var response = action("/api/pos/table/clear", managerToken, tableId, null);
            assertThat(response.getStatus()).isEqualTo(400);
            JsonNode body = body(response);
            assertThat(body.get("code").asInt()).isEqualTo(4002);
            assertThat(body.get("message").asText())
                    .contains("「" + status.getLabel() + "」", "不允许清台");
            assertThat(tableStatus(tableId)).isEqualTo(status.getCode());
        }
    }

    @Test
    @DisplayName("状态 4 但仍有未结账订单（0/1/2）：清台 4002，message 说明未结账；DB 仍为 4")
    void clearRejectsTableWithUnsettledOrders() throws Exception {
        long tableId = seedTable(storeId, "T-UNPAID", "未结账区", DiningTableStatus.PENDING_CLEAN.getCode());
        seedOrder(tableId, "T-UNPAID", 0, "10.00", 0);
        seedOrder(tableId, "T-UNPAID", 1, "20.00", 0);
        seedOrder(tableId, "T-UNPAID", 2, "30.00", 0);
        seedOrder(tableId, "T-UNPAID", 0, "40.00", 1); // deleted=1 不计

        var response = action("/api/pos/table/clear", managerToken, tableId, null);
        assertThat(response.getStatus()).isEqualTo(400);
        JsonNode body = body(response);
        assertThat(body.get("code").asInt()).isEqualTo(4002);
        assertThat(body.get("message").asText())
                .contains("「待清台」", "3 张未结账订单", "不允许清台");
        assertThat(tableStatus(tableId)).isEqualTo(DiningTableStatus.PENDING_CLEAN.getCode());
        assertThat(logCount(tableId)).isZero();
    }

    // ------------------------------------------------------------------ 4. 权限、门店与入参

    @Test
    @DisplayName("权限与总部口径：无令牌 401；总部 403（message 含总部）；收银员/店长 200；总部+storeId 仍是 4001")
    void permissionAndHeadquartersScope() throws Exception {
        assertThat(mockMvc.perform(get("/api/pos/table/list")).andReturn().getResponse().getStatus())
                .isEqualTo(401);

        String hq = login("admin", "Admin@123");
        var hqList = mockMvc.perform(get("/api/pos/table/list")
                        .header("Authorization", "Bearer " + hq))
                .andReturn().getResponse();
        assertThat(hqList.getStatus()).isEqualTo(403);
        assertThat(body(hqList).get("message").asText()).contains("总部");

        var hqWithStore = mockMvc.perform(get("/api/pos/table/list?storeId=" + storeId)
                        .header("Authorization", "Bearer " + hq))
                .andReturn().getResponse();
        assertThat(hqWithStore.getStatus()).as("判定顺序：4001 先于总部 403").isEqualTo(400);
        assertThat(body(hqWithStore).get("code").asInt()).isEqualTo(4001);

        assertThat(list(cashierToken)).isNotNull();
        assertThat(list(managerToken)).isNotNull();
    }

    @Test
    @DisplayName("三个接口带 storeId 参数或 X-Store-Id 头：一律 4001（门店只从令牌取）")
    void storeIdParamAndHeaderRejectedOnAllThree() throws Exception {
        long tableId = seedTable(storeId, "T-SCOPE", "口径区", DiningTableStatus.IDLE.getCode());

        var listByParam = listRaw("/api/pos/table/list?storeId=" + storeId, cashierToken, null);
        assertThat(listByParam.getStatus()).as("list 参数").isEqualTo(400);
        assertThat(body(listByParam).get("code").asInt()).as("list 参数").isEqualTo(4001);

        var listByHeader = listRaw("/api/pos/table/list", cashierToken, storeId);
        assertThat(listByHeader.getStatus()).as("list 头").isEqualTo(400);
        assertThat(body(listByHeader).get("code").asInt()).as("list 头").isEqualTo(4001);

        for (String path : List.of("/api/pos/table/open", "/api/pos/table/clear")) {
            var byParam = action(path + "?storeId=" + storeId, cashierToken, tableId, Map.of("tableId", tableId));
            assertThat(byParam.getStatus()).as(path + " 参数").isEqualTo(400);
            assertThat(body(byParam).get("code").asInt()).as(path + " 参数").isEqualTo(4001);

            var byHeader = action(path, cashierToken, tableId, Map.of("tableId", tableId), storeId);
            assertThat(byHeader.getStatus()).as(path + " 头").isEqualTo(400);
            assertThat(body(byHeader).get("code").asInt()).as(path + " 头").isEqualTo(4001);
        }
    }

    @Test
    @DisplayName("入参：tableId 为空 4001；请求体夹带 status 不生效（2 开台仍 4002，DB 仍 2）")
    void requestBodyCannotCarryStatus() throws Exception {
        var missing = mockMvc.perform(post("/api/pos/table/open")
                        .header("Authorization", "Bearer " + cashierToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andReturn().getResponse();
        assertThat(missing.getStatus()).isEqualTo(400);
        assertThat(body(missing).get("code").asInt()).isEqualTo(4001);
        assertThat(body(missing).get("message").asText()).contains("tableId");

        long tableId = seedTable(storeId, "T-STATUS", "入参区", DiningTableStatus.ORDERED.getCode());
        var response = action("/api/pos/table/open", cashierToken, tableId,
                Map.of("tableId", tableId, "status", DiningTableStatus.IDLE.getCode()));
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(body(response).get("code").asInt()).isEqualTo(4002);
        assertThat(tableStatus(tableId)).isEqualTo(DiningTableStatus.ORDERED.getCode());
    }

    @Test
    @DisplayName("桌台不存在 404；他店桌台 403")
    void missingAndCrossStoreTables() throws Exception {
        var missing = action("/api/pos/table/open", cashierToken, 999_999_999L, null);
        assertThat(missing.getStatus()).isEqualTo(404);

        long otherStore = seedStore("S11Y" + (System.nanoTime() % 100_000));
        long otherTable = seedTable(otherStore, "X-09", "X 区", DiningTableStatus.IDLE.getCode());
        var cross = action("/api/pos/table/open", cashierToken, otherTable, null);
        assertThat(cross.getStatus()).isEqualTo(403);
        assertThat(body(cross).get("message").asText()).contains("其他门店");
    }

    // ------------------------------------------------------------------ 辅助

    private JsonNode list(String token) throws Exception {
        var response = listRaw("/api/pos/table/list", token, null);
        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode body = body(response);
        assertThat(body.get("code").asInt()).isZero();
        return body.get("data");
    }

    private org.springframework.mock.web.MockHttpServletResponse listRaw(String path, String token, Long storeHeader)
            throws Exception {
        MockHttpServletRequestBuilder request = get(path).header("Authorization", "Bearer " + token);
        if (storeHeader != null) {
            request = request.header("X-Store-Id", String.valueOf(storeHeader));
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private JsonNode open(String token, long tableId) throws Exception {
        return okAction("/api/pos/table/open", token, tableId);
    }

    private JsonNode clear(String token, long tableId) throws Exception {
        return okAction("/api/pos/table/clear", token, tableId);
    }

    private JsonNode okAction(String path, String token, long tableId) throws Exception {
        var response = action(path, token, tableId, null);
        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        JsonNode body = body(response);
        assertThat(body.get("code").asInt()).isZero();
        return body.get("data");
    }

    private org.springframework.mock.web.MockHttpServletResponse action(String path, String token, long tableId,
                                                                         Map<String, Object> override) throws Exception {
        return action(path, token, tableId, override, null);
    }

    private org.springframework.mock.web.MockHttpServletResponse action(String path, String token, long tableId,
                                                                         Map<String, Object> override,
                                                                         Long storeHeader) throws Exception {
        MockHttpServletRequestBuilder request = post(path)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(
                        override == null ? Map.of("tableId", tableId) : override));
        if (storeHeader != null) {
            request = request.header("X-Store-Id", String.valueOf(storeHeader));
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private long seedStore(String code) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id IN (SELECT id FROM store WHERE store_code = ?)",
                code);
        jdbcTemplate.update("DELETE FROM store WHERE store_code = ?", code);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, "
                + "deleted) VALUES (?, 'I11 测试店', '', '', 1, 0, 0)", code);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, code);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        createdStores.add(id);
        return id;
    }

    private long seedTable(long store, String tableNo, String area, int status) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ? AND table_no = ?", store, tableNo);
        jdbcTemplate.update("INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) "
                + "VALUES (?, ?, ?, ?, 4, 0)", store, tableNo, area, status);
        return jdbcTemplate.queryForObject("SELECT id FROM dining_table WHERE store_id = ? AND table_no = ? "
                + "AND deleted = 0", Long.class, store, tableNo);
    }

    private void seedOrder(long tableId, String tableNo, int status, String payAmount, int deleted) {
        String orderNo = storeCode + java.time.LocalDate.now().format(DAY)
                + String.format("%04d", ORDER_SEQ.incrementAndGet());
        jdbcTemplate.update("INSERT INTO biz_order (order_no, store_id, table_id, table_no, source, status, "
                        + "guest_count, total_amount, discount_amount, pay_amount, remark, idempotent_key, "
                        + "created_at, updated_at, deleted) "
                        + "VALUES (?, ?, ?, ?, 1, ?, 1, ?, 0.00, ?, '', ?, NOW(), NOW(), ?)",
                orderNo, storeId, tableId, tableNo, status, payAmount, payAmount, "p11-" + orderNo, deleted);
    }

    /** 为指定门店造账号：口令哈希从既有演示账号复制，测试库里不出现明文口令。 */
    private Credential tokenFor(String role, String templateUsername, String password, String realName) throws Exception {
        String username = "p11_" + storeId + "_" + role.toLowerCase() + "_" + (System.nanoTime() % 1000);
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                        + "status, deleted) SELECT ?, password, ?, '', ?, ?, 1, 0 FROM sys_user WHERE username = ?",
                username, realName, role, storeId, templateUsername);
        Long userId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        createdUsers.add(userId);
        return new Credential(username, login(username, password));
    }

    private record Credential(String username, String token) {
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

    private int tableStatus(long tableId) {
        return jdbcTemplate.queryForObject("SELECT status FROM dining_table WHERE id = ?", Integer.class, tableId);
    }

    private BigDecimal amountOf(JsonNode data, String tableNo) {
        for (JsonNode node : data) {
            if (tableNo.equals(node.get("tableNo").asText())) {
                return node.get("amount").decimalValue();
            }
        }
        throw new AssertionError("列表中找不到桌台 " + tableNo + ": " + data);
    }

    private Map<String, Object> latestLog(long tableId, String action) {
        return jdbcTemplate.queryForMap("SELECT * FROM operation_log WHERE store_id = ? AND object_id = ? "
                + "AND action = ? ORDER BY id DESC LIMIT 1", storeId, tableId, action);
    }

    private int logCount(long tableId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM operation_log WHERE store_id = ? "
                + "AND object_id = ?", Integer.class, storeId, tableId);
    }

    private JsonNode body(org.springframework.mock.web.MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode body(String json) throws Exception {
        return objectMapper.readTree(json);
    }
}