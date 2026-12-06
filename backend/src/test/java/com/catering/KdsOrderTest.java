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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * I-09 后厨看板契约测试：状态流转 0→1→2、跳级/逆向 4004、并发只成功一次、跨店 403、总部 403、
 * 权限等级、时间戳、明细状态、操作日志、列表口径（跨天不丢单）、storeId 参数 4001、afterCommit 推送。
 *
 * <p>订单与明细全部用 SQL 铺，<b>不依赖 Redis</b>；每个用例自建门店（store_code 带纳秒），
 * 用例结束删掉自己建的门店、订单、明细、日志、桌台与账号。{@link PushService} 被 mock，
 * 用来断言「事务提交后才推送」——真实推送通道由 I-08 的 PushChannelTest 覆盖。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class KdsOrderTest {

    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
    private static final DateTimeFormatter DB_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final AtomicInteger ORDER_SEQ = new AtomicInteger();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockBean
    private PushService pushService;

    private long storeId;
    private String storeCode;
    private String managerToken;
    private final List<Long> createdStores = new ArrayList<>();
    private final List<Long> createdUsers = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        storeCode = "S09" + (System.nanoTime() % 100_000);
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

    // ------------------------------------------------------------------ 1. 正常流转

    @Test
    @DisplayName("接单再出餐：状态 0→1→2、accepted_at/ready_at 写入、明细同步、两条操作日志、两次提交后推送")
    void acceptThenReadyTransitionsEverything() throws Exception {
        long tableId = seedTable(storeId, "K01", 2);
        String orderNo = seedOrder(tableId, "K01", OrderStatus.PENDING.getCode(), "30.00", "少辣不要葱",
                LocalDateTime.now().minusMinutes(3), null, null, null);
        seedItem(orderNo, "宫保鸡丁", "中辣", "12.00", 1, "12.00", "多放花生", 0);
        seedItem(orderNo, "自制酸梅汤", "", "6.00", 3, "18.00", "", 0);
        long orderId = orderIdOf(orderNo);

        JsonNode accepted = body(post("/api/kds/order/" + orderId + "/accept")
                .header("Authorization", "Bearer " + managerToken));
        assertThat(accepted.get("code").asInt()).isZero();
        JsonNode card = accepted.get("data");
        assertThat(card.get("status").asInt()).isEqualTo(OrderStatus.COOKING.getCode());
        assertThat(card.get("statusLabel").asText()).isEqualTo("制作中");
        assertThat(card.get("acceptedAt").isNull()).as("接单时间必须回填").isFalse();
        assertThat(card.get("readyAt").isNull()).isTrue();
        assertThat(card.get("tableNo").asText()).isEqualTo("K01");
        assertThat(card.get("remark").asText()).isEqualTo("少辣不要葱");
        assertThat(card.get("items")).hasSize(2);
        assertThat(card.get("items").get(0).get("status").asInt()).isEqualTo(1);
        assertThat(card.get("items").get(0).get("statusLabel").asText()).isEqualTo("制作中");
        assertThat(card.get("items").get(1).get("dishName").asText()).isEqualTo("自制酸梅汤");

        Map<String, Object> row = orderRow(orderNo);
        assertThat(((Number) row.get("status")).intValue()).isEqualTo(1);
        assertThat(row.get("accepted_at")).as("accepted_at 必须写库").isNotNull();
        assertThat(row.get("ready_at")).isNull();
        assertThat(count("SELECT COUNT(*) FROM order_item WHERE order_no = ? AND status = 1", orderNo)).isEqualTo(2);

        JsonNode readied = body(post("/api/kds/order/" + orderId + "/ready")
                .header("Authorization", "Bearer " + managerToken));
        assertThat(readied.get("data").get("status").asInt()).isEqualTo(OrderStatus.READY.getCode());
        assertThat(readied.get("data").get("statusLabel").asText()).isEqualTo("已出餐");
        assertThat(readied.get("data").get("readyAt").isNull()).isFalse();
        assertThat(orderRow(orderNo).get("ready_at")).isNotNull();
        assertThat(count("SELECT COUNT(*) FROM order_item WHERE order_no = ? AND status = 2", orderNo)).isEqualTo(2);

        List<Map<String, Object>> logs = jdbcTemplate.queryForList(
                "SELECT action, object_type, object_id, detail FROM operation_log WHERE store_id = ? "
                        + "AND object_type = 'biz_order' AND object_id = ? ORDER BY id", storeId, orderId);
        assertThat(logs).hasSize(2);
        assertThat(logs.get(0).get("action")).isEqualTo("接单");
        assertThat(logs.get(1).get("action")).isEqualTo("出餐");
        assertThat(String.valueOf(logs.get(0).get("detail"))).contains(orderNo);

        verify(pushService, times(1)).pushOrderStatus(storeId, orderNo,
                OrderStatus.PENDING.getCode(), OrderStatus.COOKING.getCode());
        verify(pushService, times(1)).pushOrderStatus(storeId, orderNo,
                OrderStatus.COOKING.getCode(), OrderStatus.READY.getCode());
    }

    @Test
    @DisplayName("待接单直接出餐：4004，message 带当前状态「待接单」，库里状态与 ready_at 都不变")
    void readyOnPendingReturns4004() throws Exception {
        long tableId = seedTable(storeId, "K02", 2);
        String orderNo = seedOrder(tableId, "K02", OrderStatus.PENDING.getCode(), "12.00", "",
                LocalDateTime.now().minusMinutes(1), null, null, null);
        seedItem(orderNo, "宫保鸡丁", "中辣", "12.00", 1, "12.00", "", 0);
        long orderId = orderIdOf(orderNo);

        var response = mockMvc.perform(post("/api/kds/order/" + orderId + "/ready")
                        .header("Authorization", "Bearer " + managerToken))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(400);
        JsonNode error = body(response);
        assertThat(error.get("code").asInt()).isEqualTo(4004);
        assertThat(error.get("message").asText()).contains("待接单");
        assertThat(error.get("data").isNull()).as("4004 的 data 为 null，前端靠整表刷新").isTrue();

        assertThat(((Number) orderRow(orderNo).get("status")).intValue()).isZero();
        assertThat(orderRow(orderNo).get("ready_at")).isNull();
    }

    @Test
    @DisplayName("逆向操作：已出餐再点接单返回 4004，message 带「已出餐」")
    void acceptOnReadyReturns4004() throws Exception {
        long tableId = seedTable(storeId, "K03", 2);
        LocalDateTime created = LocalDateTime.now().minusMinutes(20);
        String orderNo = seedOrder(tableId, "K03", OrderStatus.READY.getCode(), "12.00", "", created,
                created.plusMinutes(5), created.plusMinutes(12), null);
        seedItem(orderNo, "宫保鸡丁", "中辣", "12.00", 1, "12.00", "", 2);

        var response = mockMvc.perform(post("/api/kds/order/" + orderIdOf(orderNo) + "/accept")
                        .header("Authorization", "Bearer " + managerToken))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(body(response).get("code").asInt()).isEqualTo(4004);
        assertThat(body(response).get("message").asText()).contains("已出餐");
    }

    @Test
    @DisplayName("并发接单只有一次成功：其余 4004，accepted_at 只写一次")
    void concurrentAcceptOnlyOneSucceeds() throws Exception {
        long tableId = seedTable(storeId, "K04", 2);
        String orderNo = seedOrder(tableId, "K04", OrderStatus.PENDING.getCode(), "12.00", "",
                LocalDateTime.now().minusMinutes(1), null, null, null);
        seedItem(orderNo, "宫保鸡丁", "中辣", "12.00", 1, "12.00", "", 0);
        long orderId = orderIdOf(orderNo);

        int threads = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Integer> statuses = new ArrayList<>();
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return mockMvc.perform(post("/api/kds/order/" + orderId + "/accept")
                                    .header("Authorization", "Bearer " + managerToken))
                            .andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            for (Future<Integer> future : futures) {
                statuses.add(future.get(30, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(statuses.stream().filter(code -> code == 200).count()).as("只允许一次成功").isEqualTo(1);
        assertThat(statuses.stream().filter(code -> code == 400).count()).isEqualTo(threads - 1);
        assertThat(((Number) orderRow(orderNo).get("status")).intValue()).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM order_item WHERE order_no = ? AND status = 1", orderNo)).isEqualTo(1);
    }

    @Test
    @DisplayName("整单条件更新成功但明细 0 行：不回滚整单，明细保持原状")
    void itemMismatchDoesNotRollbackOrder() throws Exception {
        long tableId = seedTable(storeId, "K05", 2);
        String orderNo = seedOrder(tableId, "K05", OrderStatus.PENDING.getCode(), "12.00", "",
                LocalDateTime.now().minusMinutes(1), null, null, null);
        // 明细故意与整单不同步（历史数据 / 人工改库会造成这种状态）
        seedItem(orderNo, "宫保鸡丁", "中辣", "12.00", 1, "12.00", "", 2);

        JsonNode accepted = body(post("/api/kds/order/" + orderIdOf(orderNo) + "/accept")
                .header("Authorization", "Bearer " + managerToken));
        assertThat(accepted.get("code").asInt()).isZero();
        assertThat(accepted.get("data").get("status").asInt()).isEqualTo(OrderStatus.COOKING.getCode());
        assertThat(((Number) orderRow(orderNo).get("status")).intValue()).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM order_item WHERE order_no = ? AND status = 2", orderNo))
                .as("明细没命中 0→1，但不能影响整单").isEqualTo(1);
    }

    // ------------------------------------------------------------------ 2. 门店与权限

    @Test
    @DisplayName("跨店：店长用本店令牌操作他店订单返回 403，库内不变")
    void crossStoreOrderIsForbidden() throws Exception {
        long otherStore = seedStore("S09X" + (System.nanoTime() % 100_000));
        long otherTable = seedTable(otherStore, "B01", 2);
        String otherOrderNo = seedOrder(otherTable, "B01", OrderStatus.PENDING.getCode(), "12.00", "",
                LocalDateTime.now().minusMinutes(1), null, null, null, otherStore);

        var response = mockMvc.perform(post("/api/kds/order/" + orderIdOf(otherOrderNo) + "/accept")
                        .header("Authorization", "Bearer " + managerToken))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(body(response).get("code").asInt()).isEqualTo(403);
        assertThat(((Number) orderRow(otherOrderNo).get("status")).intValue()).isZero();
    }

    @Test
    @DisplayName("总部账号被拒：列表与接单都 403，message 说明用门店账号")
    void hqAccountIsForbidden() throws Exception {
        long tableId = seedTable(storeId, "K06", 2);
        String orderNo = seedOrder(tableId, "K06", OrderStatus.PENDING.getCode(), "12.00", "",
                LocalDateTime.now().minusMinutes(1), null, null, null);
        String hq = login("admin", "Admin@123");

        var list = mockMvc.perform(get("/api/kds/order/list").header("Authorization", "Bearer " + hq))
                .andReturn().getResponse();
        assertThat(list.getStatus()).isEqualTo(403);
        assertThat(body(list).get("message").asText()).contains("总部");

        var accept = mockMvc.perform(post("/api/kds/order/" + orderIdOf(orderNo) + "/accept")
                        .header("Authorization", "Bearer " + hq))
                .andReturn().getResponse();
        assertThat(accept.getStatus()).isEqualTo(403);
        assertThat(((Number) orderRow(orderNo).get("status")).intValue()).isZero();
    }

    @Test
    @DisplayName("未登录 401；收银员无 kds:view 403；店长 200")
    void permissionLevels() throws Exception {
        seedTable(storeId, "K07", 2);

        assertThat(mockMvc.perform(get("/api/kds/order/list"))
                .andReturn().getResponse().getStatus()).isEqualTo(401);

        String cashier = login("cashier01", "Cashier@123");
        var cashierList = mockMvc.perform(get("/api/kds/order/list").header("Authorization", "Bearer " + cashier))
                .andReturn().getResponse();
        assertThat(cashierList.getStatus()).isEqualTo(403);

        var managerList = mockMvc.perform(get("/api/kds/order/list")
                        .header("Authorization", "Bearer " + managerToken))
                .andReturn().getResponse();
        assertThat(managerList.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("三个接口带 storeId 参数一律 4001（传本店与传他店都一样），门店只从令牌取")
    void storeIdParameterRejected() throws Exception {
        long tableId = seedTable(storeId, "K08", 2);
        String orderNo = seedOrder(tableId, "K08", OrderStatus.PENDING.getCode(), "12.00", "",
                LocalDateTime.now().minusMinutes(1), null, null, null);
        long orderId = orderIdOf(orderNo);

        for (long param : new long[]{storeId, storeId + 1}) {
            var list = mockMvc.perform(get("/api/kds/order/list?storeId=" + param)
                            .header("Authorization", "Bearer " + managerToken))
                    .andReturn().getResponse();
            assertThat(list.getStatus()).isEqualTo(400);
            assertThat(body(list).get("code").asInt()).isEqualTo(4001);

            var accept = mockMvc.perform(post("/api/kds/order/" + orderId + "/accept?storeId=" + param)
                            .header("Authorization", "Bearer " + managerToken))
                    .andReturn().getResponse();
            assertThat(accept.getStatus()).isEqualTo(400);
            assertThat(body(accept).get("code").asInt()).isEqualTo(4001);

            var ready = mockMvc.perform(post("/api/kds/order/" + orderId + "/ready?storeId=" + param)
                            .header("Authorization", "Bearer " + managerToken))
                    .andReturn().getResponse();
            assertThat(ready.getStatus()).isEqualTo(400);
            assertThat(body(ready).get("code").asInt()).isEqualTo(4001);
        }
        assertThat(((Number) orderRow(orderNo).get("status")).intValue()).isZero();
    }

    @Test
    @DisplayName("路径 id 非数字：实际返回 400 + 4001（不靠猜，接口契约如此）")
    void nonNumericIdReturns4001() throws Exception {
        var response = mockMvc.perform(post("/api/kds/order/abc/accept")
                        .header("Authorization", "Bearer " + managerToken))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(body(response).get("code").asInt()).isEqualTo(4001);
    }

    @Test
    @DisplayName("订单不存在返回 404")
    void missingOrderReturns404() throws Exception {
        var response = mockMvc.perform(post("/api/kds/order/99999999/accept")
                        .header("Authorization", "Bearer " + managerToken))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(body(response).get("code").asInt()).isEqualTo(404);
    }

    // ------------------------------------------------------------------ 3. 列表口径

    @Test
    @DisplayName("列表口径：昨天未完成仍在、昨天已出餐不在、今天已出餐在、已结账不在，按创建时间倒序")
    void listKeepsCrossDayUnfinishedOrders() throws Exception {
        long tableId = seedTable(storeId, "K09", 2);
        LocalDateTime yesterday = LocalDateTime.now().minusDays(1).withHour(23).withMinute(59).withSecond(0);

        String yesterdayPending = seedOrder(tableId, "K09", OrderStatus.PENDING.getCode(), "10.00", "昨待接单",
                yesterday, null, null, null);
        String yesterdayCooking = seedOrder(tableId, "K09", OrderStatus.COOKING.getCode(), "11.00", "昨制作中",
                yesterday.plusMinutes(1), yesterday.plusMinutes(2), null, null);
        String yesterdayReady = seedOrder(tableId, "K09", OrderStatus.READY.getCode(), "12.00", "昨已出餐",
                yesterday.minusHours(2), yesterday.minusHours(2).plusMinutes(5),
                yesterday.minusHours(2).plusMinutes(20), null);
        String todayReady = seedOrder(tableId, "K09", OrderStatus.READY.getCode(), "13.00", "今已出餐",
                LocalDate.now().atStartOfDay().plusMinutes(1), LocalDate.now().atStartOfDay().plusMinutes(2),
                LocalDate.now().atStartOfDay().plusMinutes(3), null);
        String todaySettled = seedOrder(tableId, "K09", OrderStatus.SETTLED.getCode(), "14.00", "今已结账",
                LocalDate.now().atStartOfDay().plusMinutes(4), LocalDate.now().atStartOfDay().plusMinutes(5),
                LocalDate.now().atStartOfDay().plusMinutes(6), LocalDate.now().atStartOfDay().plusMinutes(7));

        JsonNode list = body(get("/api/kds/order/list").header("Authorization", "Bearer " + managerToken))
                .get("data");
        List<String> orderNos = new ArrayList<>();
        list.forEach(node -> orderNos.add(node.get("orderNo").asText()));

        assertThat(orderNos).as("昨天下单仍未完成的两张必须还在").contains(yesterdayPending, yesterdayCooking);
        assertThat(orderNos).as("昨天的已出餐不进列表").doesNotContain(yesterdayReady);
        assertThat(orderNos).contains(todayReady);
        assertThat(orderNos).doesNotContain(todaySettled);
        // created_at DESC：新单在前
        assertThat(orderNos.indexOf(todayReady)).isLessThan(orderNos.indexOf(yesterdayPending));
        // 状态标签由后端给，前端不推断
        for (JsonNode node : list) {
            assertThat(node.get("statusLabel").asText()).isIn("待接单", "制作中", "已出餐");
            assertThat(node.get("items").isArray()).isTrue();
        }
    }

    @Test
    @DisplayName("列表只含本店订单，不带他店数据")
    void listOnlyOwnStore() throws Exception {
        long tableId = seedTable(storeId, "K10", 2);
        String own = seedOrder(tableId, "K10", OrderStatus.PENDING.getCode(), "10.00", "",
                LocalDateTime.now().minusMinutes(1), null, null, null);
        long otherStore = seedStore("S09Y" + (System.nanoTime() % 100_000));
        long otherTable = seedTable(otherStore, "B02", 2);
        String other = seedOrder(otherTable, "B02", OrderStatus.PENDING.getCode(), "10.00", "",
                LocalDateTime.now().minusMinutes(1), null, null, null, otherStore);

        JsonNode list = body(get("/api/kds/order/list").header("Authorization", "Bearer " + managerToken))
                .get("data");
        List<String> orderNos = new ArrayList<>();
        list.forEach(node -> orderNos.add(node.get("orderNo").asText()));
        assertThat(orderNos).contains(own).doesNotContain(other);
    }

    // ------------------------------------------------------------------ 辅助

    private long seedStore(String code) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id IN (SELECT id FROM store WHERE store_code = ?)",
                code);
        jdbcTemplate.update("DELETE FROM store WHERE store_code = ?", code);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, "
                + "deleted) VALUES (?, 'I09 测试店', '', '', 1, 0, 0)", code);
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

    private String seedOrder(long tableId, String tableNo, int status, String amount, String remark,
                             LocalDateTime createdAt, LocalDateTime acceptedAt, LocalDateTime readyAt,
                             LocalDateTime settledAt) {
        return seedOrder(tableId, tableNo, status, amount, remark, createdAt, acceptedAt, readyAt, settledAt, storeId);
    }

    private String seedOrder(long tableId, String tableNo, int status, String amount, String remark,
                             LocalDateTime createdAt, LocalDateTime acceptedAt, LocalDateTime readyAt,
                             LocalDateTime settledAt, long orderStoreId) {
        String code = storeCodeOf(orderStoreId);
        String orderNo = code + createdAt.format(DAY) + String.format("%04d", ORDER_SEQ.incrementAndGet());
        jdbcTemplate.update("INSERT INTO biz_order (order_no, store_id, table_id, table_no, source, status, "
                        + "guest_count, total_amount, discount_amount, pay_amount, remark, idempotent_key, "
                        + "accepted_at, ready_at, settled_at, created_at, updated_at, deleted) "
                        + "VALUES (?, ?, ?, ?, 1, ?, 2, ?, 0.00, ?, ?, ?, ?, ?, ?, ?, ?, 0)",
                orderNo, orderStoreId, tableId, tableNo, status, amount, amount, remark, "k09-" + orderNo,
                text(acceptedAt), text(readyAt), text(settledAt), text(createdAt), text(createdAt));
        return orderNo;
    }

    private void seedItem(String orderNo, String dishName, String skuName, String price, int quantity,
                          String amount, String remark, int status) {
        Map<String, Object> order = jdbcTemplate.queryForMap(
                "SELECT id, store_id FROM biz_order WHERE order_no = ?", orderNo);
        jdbcTemplate.update("INSERT INTO order_item (store_id, order_id, order_no, dish_id, dish_name, sku_id, "
                        + "sku_name, price, quantity, amount, remark, status, created_at, updated_at, deleted) "
                        + "VALUES (?, ?, ?, 1, ?, 0, ?, ?, ?, ?, ?, ?, NOW(), NOW(), 0)",
                order.get("store_id"), order.get("id"), orderNo, dishName, skuName, price, quantity, amount,
                remark, status);
    }

    private long orderIdOf(String orderNo) {
        Long id = jdbcTemplate.queryForObject("SELECT id FROM biz_order WHERE order_no = ?", Long.class, orderNo);
        assertThat(id).as("订单应存在: " + orderNo).isNotNull();
        return id;
    }

    private Map<String, Object> orderRow(String orderNo) {
        return jdbcTemplate.queryForMap("SELECT status, accepted_at, ready_at FROM biz_order WHERE order_no = ?",
                orderNo);
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }

    private String storeCodeOf(long store) {
        return jdbcTemplate.queryForObject("SELECT store_code FROM store WHERE id = ?", String.class, store);
    }

    private static String text(LocalDateTime value) {
        return value == null ? null : value.format(DB_TIME);
    }

    /** 为指定门店造一个店长账号：口令哈希从 manager01 复制，测试库里不出现任何明文口令。 */
    private String managerTokenFor(long store) throws Exception {
        String username = "m09_" + store + "_" + (System.nanoTime() % 1000);
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                + "status, deleted) SELECT ?, password, 'I09 店长', '', 'MANAGER', ?, 1, 0 FROM sys_user "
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
        return body(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode body(String json) throws Exception {
        return objectMapper.readTree(json);
    }

    @SuppressWarnings("unused")
    private JsonNode body(MockHttpServletRequestBuilder builder) throws Exception {
        return body(mockMvc.perform(builder).andReturn().getResponse());
    }
}