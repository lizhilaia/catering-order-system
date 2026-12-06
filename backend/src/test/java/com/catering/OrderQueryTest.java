package com.catering;

import com.catering.common.OrderItemStatus;
import com.catering.common.OrderSource;
import com.catering.common.OrderStatus;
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
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * I-07 订单查询与导出契约测试：顾客按订单号查询（三重校验、快照、时间轴）、后台列表（分页/排序/筛选/门店范围）、
 * 后台详情（归属校验）、CSV 导出（BOM、列序、转义、筛选）。
 * <p>
 * 只连 {@code catering_order_test}。查询链路是纯读，<b>不依赖 Redis</b>：订单与明细用 SQL 直接铺，
 * 既能把 created_at / status / 三个时间戳摆成任意组合，也让本类在 Redis 未启动时照样跑。
 * 每个用例自建门店（store_code 带纳秒），互不串数据；用例结束删掉自己建的门店、订单、明细、桌台与账号。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OrderQueryTest {

    private static final long HQ_STORE_PLACEHOLDER = 1L;
    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
    private static final DateTimeFormatter DB_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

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
    /** 全局递增，保证同一 JVM 里订单号不撞 uk_order_no。 */
    private static final AtomicInteger ORDER_SEQ = new AtomicInteger();
    private final List<Long> createdStores = new ArrayList<>();
    private final List<Long> createdUsers = new ArrayList<>();

    @BeforeEach
    void setUp() {
        storeCode = "S07" + (System.nanoTime() % 100_000);
        storeId = seedStore(storeCode);
    }

    @AfterEach
    void cleanUp() {
        List<Long> stores = new ArrayList<>(createdStores);
        stores.add(storeId);
        for (Long id : stores) {
            jdbcTemplate.update("DELETE FROM order_item WHERE store_id = ?", id);
            jdbcTemplate.update("DELETE FROM biz_order WHERE store_id = ?", id);
            jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ?", id);
            jdbcTemplate.update("DELETE FROM store WHERE id = ?", id);
        }
        for (Long userId : createdUsers) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
    }

    // ------------------------------------------------------------------ 1. 顾客查询

    @Test
    @DisplayName("顾客查询：字段与快照完整，且不外泄 id/storeId/tableId/idempotentKey")
    void customerQueryReturnsSnapshotWithoutInternalFields() throws Exception {
        long tableId = seedTable(storeId, "A01", 2);
        String orderNo = seedOrder(tableId, "A01", 0, "30.00", "少辣不要葱", LocalDateTime.now().minusMinutes(9),
                null, null, null);
        seedItem(orderNo, "宫保鸡丁", "中辣", "12.00", 1, "12.00", "多放花生", 0);
        seedItem(orderNo, "自制酸梅汤", "", "6.00", 3, "18.00", "", 0);

        JsonNode data = customerOrder(orderNo, storeId, tableId);

        assertThat(data.get("orderNo").asText()).isEqualTo(orderNo);
        assertThat(data.get("tableNo").asText()).isEqualTo("A01");
        assertThat(data.get("status").asInt()).isZero();
        assertThat(data.get("statusLabel").asText()).isEqualTo("待接单");
        assertThat(data.get("totalAmount").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(data.get("payAmount").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(data.get("remark").asText()).isEqualTo("少辣不要葱");
        assertThat(data.get("createdAt").asText()).isNotBlank();
        assertThat(data.get("acceptedAt").isNull()).as("未接单应为 null，前端灰显").isTrue();
        assertThat(data.get("readyAt").isNull()).isTrue();
        assertThat(data.get("settledAt").isNull()).isTrue();

        JsonNode items = data.get("items");
        assertThat(items).hasSize(2);
        assertThat(items.get(0).get("dishName").asText()).isEqualTo("宫保鸡丁");
        assertThat(items.get(0).get("skuName").asText()).isEqualTo("中辣");
        assertThat(items.get(0).get("price").decimalValue()).isEqualByComparingTo("12.00");
        assertThat(items.get(0).get("quantity").asInt()).isEqualTo(1);
        assertThat(items.get(0).get("amount").decimalValue()).isEqualByComparingTo("12.00");
        assertThat(items.get(0).get("remark").asText()).isEqualTo("多放花生");
        assertThat(items.get(0).get("status").asInt()).isZero();
        assertThat(items.get(0).get("statusLabel").asText()).isEqualTo("待制作");
        // 无规格菜品的 sku_name 是空串，标签走明细枚举而不是订单枚举
        assertThat(items.get(1).get("skuName").asText()).isEmpty();
        assertThat(items.get(1).get("statusLabel").asText()).isEqualTo("待制作");

        // 顾客不该看到的东西：一个都不给
        String json = data.toString();
        assertThat(data.has("id")).as("不得返回订单主键").isFalse();
        assertThat(data.has("storeId")).as("不得返回门店").isFalse();
        assertThat(data.has("tableId")).as("不得返回桌台主键").isFalse();
        assertThat(json).doesNotContain("idempotentKey").doesNotContain("operatorId");
    }

    @Test
    @DisplayName("接单后查询同步：状态标签与 acceptedAt 立即更新，未到达的时间仍为 null")
    void customerQueryReflectsStatusChangeImmediately() throws Exception {
        long tableId = seedTable(storeId, "A01", 2);
        String orderNo = seedOrder(tableId, "A01", 0, "12.00", "", LocalDateTime.now().minusMinutes(5),
                null, null, null);
        seedItem(orderNo, "宫保鸡丁", "中辣", "12.00", 1, "12.00", "", 0);

        JsonNode before = customerOrder(orderNo, storeId, tableId);
        assertThat(before.get("statusLabel").asText()).isEqualTo("待接单");
        assertThat(before.get("acceptedAt").isNull()).isTrue();

        LocalDateTime acceptedAt = LocalDateTime.now().minusMinutes(2).withNano(0);
        jdbcTemplate.update("UPDATE biz_order SET status = 1, accepted_at = ? WHERE order_no = ?",
                acceptedAt.format(DB_TIME), orderNo);

        JsonNode after = customerOrder(orderNo, storeId, tableId);
        assertThat(after.get("status").asInt()).isEqualTo(1);
        assertThat(after.get("statusLabel").asText()).isEqualTo("制作中");
        // JSON 里的时间是 ISO 形式，只按日期段 + 时分比对，不去猜分隔符
        String acceptedText = after.get("acceptedAt").asText();
        assertThat(acceptedText).startsWith(acceptedAt.toLocalDate().toString());
        assertThat(acceptedText).contains(String.format("%02d:%02d", acceptedAt.getHour(), acceptedAt.getMinute()));
        assertThat(after.get("readyAt").isNull()).as("未出餐不能有时间").isTrue();
        assertThat(after.get("settledAt").isNull()).isTrue();
    }

    @Test
    @DisplayName("同店另一桌的令牌查本桌订单：4001「订单不存在」，一个字段都不回")
    void customerQueryRejectsOtherTableInSameStore() throws Exception {
        long ownTable = seedTable(storeId, "A01", 2);
        long otherTable = seedTable(storeId, "A02", 0);
        String orderNo = seedOrder(ownTable, "A01", 0, "12.00", "秘密备注", LocalDateTime.now().minusMinutes(1),
                null, null, null);
        seedItem(orderNo, "宫保鸡丁", "中辣", "12.00", 1, "12.00", "", 0);

        JsonNode body = body(get("/api/customer/order/" + orderNo)
                .header("Authorization", "Bearer " + guestToken(storeId, otherTable)));
        assertThat(body.get("code").asInt()).isEqualTo(4001);
        assertThat(body.get("message").asText()).isEqualTo("订单不存在");
        assertThat(body.hasNonNull("data")).as("错误响应不能带数据").isFalse();
    }

    @Test
    @DisplayName("他店令牌查不到：与不存在同一句 4001")
    void customerQueryRejectsOtherStore() throws Exception {
        long tableId = seedTable(storeId, "A01", 2);
        String orderNo = seedOrder(tableId, "A01", 0, "12.00", "", LocalDateTime.now().minusMinutes(1),
                null, null, null);
        seedItem(orderNo, "宫保鸡丁", "中辣", "12.00", 1, "12.00", "", 0);

        long otherStore = seedStore("S07X" + (System.nanoTime() % 100_000));
        long otherTable = seedTable(otherStore, "B01", 0);

        JsonNode body = body(get("/api/customer/order/" + orderNo)
                .header("Authorization", "Bearer " + guestToken(otherStore, otherTable)));
        assertThat(body.get("code").asInt()).isEqualTo(4001);
        assertThat(body.get("message").asText()).isEqualTo("订单不存在");
    }

    @Test
    @DisplayName("订单号不存在与逻辑删除的订单都是 4001「订单不存在」")
    void customerQueryRejectsUnknownAndDeletedOrder() throws Exception {
        long tableId = seedTable(storeId, "A01", 2);
        String token = guestToken(storeId, tableId);

        JsonNode missing = body(get("/api/customer/order/" + storeCode + "209912319999")
                .header("Authorization", "Bearer " + token));
        assertThat(missing.get("code").asInt()).isEqualTo(4001);
        assertThat(missing.get("message").asText()).isEqualTo("订单不存在");

        String orderNo = seedOrder(tableId, "A01", 0, "12.00", "", LocalDateTime.now(), null, null, null);
        seedItem(orderNo, "宫保鸡丁", "中辣", "12.00", 1, "12.00", "", 0);
        jdbcTemplate.update("UPDATE biz_order SET deleted = 1 WHERE order_no = ?", orderNo);
        JsonNode deleted = body(get("/api/customer/order/" + orderNo)
                .header("Authorization", "Bearer " + token));
        assertThat(deleted.get("code").asInt()).isEqualTo(4001);
    }

    @Test
    @DisplayName("顾客查询鉴权：无令牌 401、员工令牌 403；带 storeId 参数 4001")
    void customerQueryKeepsGuestScope() throws Exception {
        long tableId = seedTable(storeId, "A01", 2);
        String orderNo = seedOrder(tableId, "A01", 0, "12.00", "", LocalDateTime.now(), null, null, null);
        seedItem(orderNo, "宫保鸡丁", "中辣", "12.00", 1, "12.00", "", 0);

        assertThat(mockMvc.perform(get("/api/customer/order/" + orderNo))
                .andReturn().getResponse().getStatus()).isEqualTo(401);

        var employee = mockMvc.perform(get("/api/customer/order/" + orderNo)
                        .header("Authorization", "Bearer " + login("admin", "Admin@123")))
                .andReturn().getResponse();
        assertThat(employee.getStatus()).isEqualTo(403);

        var withStore = mockMvc.perform(get("/api/customer/order/" + orderNo)
                        .param("storeId", String.valueOf(storeId))
                        .header("Authorization", "Bearer " + guestToken(storeId, tableId)))
                .andReturn().getResponse();
        assertThat(withStore.getStatus()).isEqualTo(400);
        assertThat(body(withStore).get("code").asInt()).isEqualTo(4001);
    }

    // ------------------------------------------------------------------ 2. 后台列表

    @Test
    @DisplayName("后台列表：默认每页 20、total 正确、created_at desc 且返回 id")
    void adminListDefaultsTo20AndSortsByCreatedAtDesc() throws Exception {
        long tableId = seedTable(storeId, "A01", 2);
        List<String> orderNos = new ArrayList<>();
        LocalDateTime base = LocalDateTime.of(2026, 11, 20, 10, 0, 0);
        for (int i = 0; i < 25; i++) {
            orderNos.add(seedOrder(tableId, "A01", 0, "10.00", "", base.plusMinutes(i), null, null, null));
        }
        String token = hqToken();

        JsonNode data = body(get("/api/admin/orders?storeId=" + storeId)
                .header("Authorization", "Bearer " + token)).get("data");
        assertThat(data.get("pageNum").asLong()).isEqualTo(1);
        assertThat(data.get("pageSize").asLong()).isEqualTo(20);
        assertThat(data.get("total").asLong()).isEqualTo(25);
        assertThat(data.get("list")).hasSize(20);
        // 最新的一条排在最前
        assertThat(data.get("list").get(0).get("orderNo").asText()).isEqualTo(orderNos.get(24));
        assertThat(data.get("list").get(19).get("orderNo").asText()).isEqualTo(orderNos.get(5));

        JsonNode first = data.get("list").get(0);
        assertThat(first.get("id").asLong()).isPositive();
        assertThat(first.get("source").asInt()).isEqualTo(1);
        assertThat(first.get("sourceLabel").asText()).isEqualTo("扫码");
        assertThat(first.get("statusLabel").asText()).isEqualTo("待接单");
        assertThat(first.get("tableNo").asText()).isEqualTo("A01");
        assertThat(first.get("totalAmount").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(first.get("payAmount").decimalValue()).isEqualByComparingTo("10.00");

        JsonNode second = body(get("/api/admin/orders?storeId=" + storeId + "&pageNum=2")
                .header("Authorization", "Bearer " + token)).get("data");
        assertThat(second.get("list")).hasSize(5);
        assertThat(second.get("list").get(0).get("orderNo").asText()).isEqualTo(orderNos.get(4));
    }

    @Test
    @DisplayName("后台列表：日期含首尾两天（含 23:59:59）与状态筛选生效")
    void adminListFiltersByDateAndStatus() throws Exception {
        long tableId = seedTable(storeId, "A01", 2);
        LocalDate today = LocalDate.now();
        // 三天各一条，外加今天 23:59:59 这条边界
        seedOrder(tableId, "A01", 0, "10.00", "", today.minusDays(2).atTime(12, 0), null, null, null);
        seedOrder(tableId, "A01", 0, "10.00", "", today.minusDays(1).atTime(12, 0), null, null, null);
        String todayNoon = seedOrder(tableId, "A01", 0, "10.00", "", today.atTime(12, 0), null, null, null);
        String todayTail = seedOrder(tableId, "A01", 1, "10.00", "", today.atTime(23, 59, 59),
                today.atTime(23, 59, 59), null, null);

        String token = hqToken();
        JsonNode onlyToday = body(get("/api/admin/orders?storeId=" + storeId
                + "&dateFrom=" + today + "&dateTo=" + today)
                .header("Authorization", "Bearer " + token)).get("data");
        assertThat(onlyToday.get("total").asLong()).isEqualTo(2);
        assertThat(onlyToday.get("list").get(0).get("orderNo").asText()).isEqualTo(todayTail);
        assertThat(onlyToday.get("list").get(1).get("orderNo").asText()).isEqualTo(todayNoon);

        JsonNode ranged = body(get("/api/admin/orders?storeId=" + storeId
                + "&dateFrom=" + today.minusDays(1) + "&dateTo=" + today)
                .header("Authorization", "Bearer " + token)).get("data");
        assertThat(ranged.get("total").asLong()).isEqualTo(3);

        JsonNode cooking = body(get("/api/admin/orders?storeId=" + storeId + "&status=1")
                .header("Authorization", "Bearer " + token)).get("data");
        assertThat(cooking.get("total").asLong()).isEqualTo(1);
        assertThat(cooking.get("list").get(0).get("orderNo").asText()).isEqualTo(todayTail);
        assertThat(cooking.get("list").get(0).get("statusLabel").asText()).isEqualTo("制作中");

        JsonNode combined = body(get("/api/admin/orders?storeId=" + storeId
                + "&dateFrom=" + today + "&dateTo=" + today + "&status=1")
                .header("Authorization", "Bearer " + token)).get("data");
        assertThat(combined.get("total").asLong()).isEqualTo(1);
    }

    @Test
    @DisplayName("店长只见本店；传他店 storeId 由拦截器 403；总部不传 storeId 4001")
    void adminListEnforcesStoreScope() throws Exception {
        long tableId = seedTable(storeId, "A01", 2);
        seedOrder(tableId, "A01", 0, "10.00", "", LocalDateTime.now(), null, null, null);
        long otherStore = seedStore("S07Y" + (System.nanoTime() % 100_000));
        long otherTable = seedTable(otherStore, "B01", 0);
        seedOrder(otherTable, "B01", 0, "20.00", "", LocalDateTime.now(), null, null, null);

        String manager = managerTokenFor(storeId);
        JsonNode own = body(get("/api/admin/orders").header("Authorization", "Bearer " + manager)).get("data");
        assertThat(own.get("total").asLong()).isEqualTo(1);
        assertThat(own.get("list").get(0).get("orderNo").asText()).isNotBlank();

        var cross = mockMvc.perform(get("/api/admin/orders?storeId=" + otherStore)
                        .header("Authorization", "Bearer " + manager))
                .andReturn().getResponse();
        assertThat(cross.getStatus()).isEqualTo(403);
        assertThat(body(cross).get("code").asInt()).isEqualTo(403);
        // Result 结构里 data 始终存在（值为 null），所以要判的是「没数据」而不是「有字段」
        assertThat(body(cross).path("data").isNull()).as("403 不能带出任何订单数据").isTrue();

        var hqMissing = mockMvc.perform(get("/api/admin/orders").header("Authorization", "Bearer " + hqToken()))
                .andReturn().getResponse();
        assertThat(hqMissing.getStatus()).isEqualTo(400);
        JsonNode hqBody = body(hqMissing);
        assertThat(hqBody.get("code").asInt()).isEqualTo(4001);
        assertThat(hqBody.get("message").asText()).isEqualTo("总部调用须指定门店 storeId");
    }

    @Test
    @DisplayName("列表参数边界：状态 6、日期倒置、每页 101/0、页码 0、日期格式错一律 4001")
    void adminListRejectsInvalidParams() throws Exception {
        long tableId = seedTable(storeId, "A01", 2);
        seedOrder(tableId, "A01", 0, "10.00", "", LocalDateTime.now(), null, null, null);
        String token = hqToken();
        LocalDate today = LocalDate.now();

        assertParamError("/api/admin/orders?storeId=" + storeId + "&status=6", token);
        assertParamError("/api/admin/orders?storeId=" + storeId + "&status=-1", token);
        assertParamError("/api/admin/orders?storeId=" + storeId
                + "&dateFrom=" + today + "&dateTo=" + today.minusDays(1), token);
        assertParamError("/api/admin/orders?storeId=" + storeId + "&pageSize=101", token);
        assertParamError("/api/admin/orders?storeId=" + storeId + "&pageSize=0", token);
        assertParamError("/api/admin/orders?storeId=" + storeId + "&pageNum=0", token);
        assertParamError("/api/admin/orders?storeId=" + storeId + "&dateFrom=2026-13-45", token);
        assertParamError("/api/admin/orders?storeId=" + storeId + "&dateFrom=昨天", token);
    }

    @Test
    @DisplayName("权限按角色等级判定：order:view 最小角色 CASHIER，收银员可读列表；无令牌 401")
    void orderViewPermissionFollowsRoleLevel() throws Exception {
        long tableId = seedTable(storeId, "A01", 2);
        seedOrder(tableId, "A01", 0, "10.00", "", LocalDateTime.now(), null, null, null);

        assertThat(mockMvc.perform(get("/api/admin/orders?storeId=" + storeId))
                .andReturn().getResponse().getStatus()).isEqualTo(401);

        // order:view 的最小角色是 CASHIER，总部账号一律可见，这里用只读校验反证：
        // 收银员令牌能过（说明权限点判定按等级而非「只有管理员能看」）
        String cashier = login("cashier01", "Cashier@123");
        assertThat(mockMvc.perform(get("/api/admin/orders?storeId=" + HQ_STORE_PLACEHOLDER)
                        .header("Authorization", "Bearer " + cashier))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
    }

    // ------------------------------------------------------------------ 3. 后台详情

    @Test
    @DisplayName("详情：明细与备注完整；不存在 404；店长查他店订单 403")
    void adminDetailReturnsItemsAndEnforcesScope() throws Exception {
        long tableId = seedTable(storeId, "A01", 2);
        String orderNo = seedOrder(tableId, "A01", 2, "30.00", "整单备注",
                LocalDateTime.now().minusHours(2), LocalDateTime.now().minusHours(2).plusMinutes(3),
                LocalDateTime.now().minusMinutes(10), null);
        long orderId = orderId(orderNo);
        seedItem(orderNo, "宫保鸡丁", "中辣", "12.00", 2, "24.00", "少放辣", 2);
        seedItem(orderNo, "凉拌黄瓜", "默认", "6.00", 1, "6.00", "", 0);

        String token = hqToken();
        JsonNode data = body(get("/api/admin/orders/" + orderId).header("Authorization", "Bearer " + token)).get("data");
        assertThat(data.get("id").asLong()).isEqualTo(orderId);
        assertThat(data.get("orderNo").asText()).isEqualTo(orderNo);
        assertThat(data.get("storeId").asLong()).isEqualTo(storeId);
        assertThat(data.has("storeName")).as("详情不返回门店名").isFalse();
        assertThat(data.get("tableNo").asText()).isEqualTo("A01");
        assertThat(data.get("status").asInt()).isEqualTo(2);
        assertThat(data.get("statusLabel").asText()).isEqualTo("已出餐");
        assertThat(data.get("sourceLabel").asText()).isEqualTo("扫码");
        assertThat(data.get("remark").asText()).isEqualTo("整单备注");
        assertThat(data.get("totalAmount").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(data.get("discountAmount").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(data.get("payAmount").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(data.get("settledAt").isNull()).as("未结账不能有时间").isTrue();
        assertThat(data.get("items")).hasSize(2);
        assertThat(data.get("items").get(0).get("remark").asText()).isEqualTo("少放辣");
        assertThat(data.get("items").get(0).get("statusLabel").asText()).isEqualTo("已出餐");
        assertThat(data.get("items").get(1).get("statusLabel").asText()).isEqualTo("待制作");

        assertThat(mockMvc.perform(get("/api/admin/orders/999999999")
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse().getStatus()).isEqualTo(404);

        String manager = managerTokenFor(storeId);
        long otherStore = seedStore("S07Z" + (System.nanoTime() % 100_000));
        long otherTable = seedTable(otherStore, "B01", 0);
        String otherOrder = seedOrder(otherTable, "B01", 0, "20.00", "", LocalDateTime.now(), null, null, null);
        var forbidden = mockMvc.perform(get("/api/admin/orders/" + orderId(otherOrder))
                        .header("Authorization", "Bearer " + manager))
                .andReturn().getResponse();
        assertThat(forbidden.getStatus()).isEqualTo(403);
        assertThat(body(forbidden).path("data").isNull()).as("越店详情不能带出数据").isTrue();
    }

    // ------------------------------------------------------------------ 4. 导出

    @Test
    @DisplayName("导出：UTF-8 BOM、附件头、六列同序、筛选生效、逗号转义")
    void exportCsvMatchesListColumns() throws Exception {
        // 桌号带逗号与引号，验证 CSV 转义
        long tableId = seedTable(storeId, "A,1", 2);
        LocalDate today = LocalDate.now();
        String inRange = seedOrder(tableId, "A,1", 1, "30.00", "", today.atTime(11, 0), today.atTime(11, 1),
                null, null);
        seedItem(inRange, "宫保鸡丁", "中辣", "12.00", 1, "12.00", "", 0);
        seedOrder(tableId, "A,1", 0, "10.00", "", today.minusDays(3).atTime(11, 0), null, null, null);

        MockHttpServletResponse response = mockMvc.perform(get("/api/admin/orders/export")
                        .param("storeId", String.valueOf(storeId))
                        .param("dateFrom", today.toString())
                        .param("dateTo", today.toString())
                        .header("Authorization", "Bearer " + hqToken()))
                .andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).isEqualTo("text/csv;charset=UTF-8");
        assertThat(response.getHeader("Content-Disposition")).contains("attachment").contains("orders-" + today.format(DAY) + ".csv");

        byte[] raw = response.getContentAsByteArray();
        assertThat(raw[0] & 0xFF).as("BOM 第 1 字节").isEqualTo(0xEF);
        assertThat(raw[1] & 0xFF).as("BOM 第 2 字节").isEqualTo(0xBB);
        assertThat(raw[2] & 0xFF).as("BOM 第 3 字节").isEqualTo(0xBF);

        String csv = new String(raw, StandardCharsets.UTF_8);
        assertThat(csv).startsWith("\uFEFF");
        // 表头比对先剔掉 BOM，否则第一行首字符不是引号而是 U+FEFF
        List<String> lines = csv.substring(1).lines().filter(line -> !line.isBlank()).toList();
        assertThat(lines).hasSize(2);
        assertThat(lines.get(0)).isEqualTo("\"订单号\",\"桌台\",\"来源\",\"金额\",\"状态\",\"下单时间\"");

        // 数据列与列表逐列一致：金额取 payAmount，标签取枚举
        assertThat(lines.get(1)).isEqualTo("\"" + inRange + "\",\"A,1\",\"扫码\",\"30.00\",\"制作中\",\""
                + today.atTime(11, 0).format(DB_TIME) + "\"");
        assertThat(csv).doesNotContain(today.minusDays(3).toString()).as("日期筛选外的单不得出现在导出里");

        // 无筛选时导出全部，行数 = 订单数 + 表头
        MockHttpServletResponse all = mockMvc.perform(get("/api/admin/orders/export")
                        .param("storeId", String.valueOf(storeId))
                        .header("Authorization", "Bearer " + hqToken()))
                .andReturn().getResponse();
        assertThat(all.getContentAsString(StandardCharsets.UTF_8).lines().filter(l -> !l.isBlank()).count())
                .isEqualTo(3);
        assertThat(all.getHeader("Content-Disposition")).contains("orders-all.csv");
    }

    @Test
    @DisplayName("导出鉴权：无令牌 401、店长传他店 403、总部缺 storeId 4001")
    void exportKeepsAuthenticationAndScope() throws Exception {
        long tableId = seedTable(storeId, "A01", 2);
        seedOrder(tableId, "A01", 0, "10.00", "", LocalDateTime.now(), null, null, null);

        assertThat(mockMvc.perform(get("/api/admin/orders/export?storeId=" + storeId))
                .andReturn().getResponse().getStatus()).isEqualTo(401);

        String manager = managerTokenFor(storeId);
        long otherStore = seedStore("S07W" + (System.nanoTime() % 100_000));
        assertThat(mockMvc.perform(get("/api/admin/orders/export?storeId=" + otherStore)
                        .header("Authorization", "Bearer " + manager))
                .andReturn().getResponse().getStatus()).isEqualTo(403);

        var hqMissing = mockMvc.perform(get("/api/admin/orders/export")
                        .header("Authorization", "Bearer " + hqToken()))
                .andReturn().getResponse();
        assertThat(hqMissing.getStatus()).isEqualTo(400);
        assertThat(body(hqMissing).get("code").asInt()).isEqualTo(4001);
        // 错误响应是 JSON，不是半截 CSV
        assertThat(hqMissing.getContentType()).contains("application/json");
    }

    // ------------------------------------------------------------------ 5. 枚举一致性

    @Test
    @DisplayName("状态/来源标签与 schema.sql 注释逐字一致，终态判定不含中间态")
    void labelsMatchSchemaComments() {
        assertThat(OrderStatus.values()).hasSize(6);
        assertThat(OrderStatus.labelOf(0)).isEqualTo("待接单");
        assertThat(OrderStatus.labelOf(1)).isEqualTo("制作中");
        assertThat(OrderStatus.labelOf(2)).isEqualTo("已出餐");
        assertThat(OrderStatus.labelOf(3)).isEqualTo("已结账");
        assertThat(OrderStatus.labelOf(4)).isEqualTo("已取消");
        assertThat(OrderStatus.labelOf(5)).isEqualTo("已退款");
        assertThat(OrderStatus.isValid(6)).isFalse();
        assertThat(OrderStatus.isValid(-1)).isFalse();
        assertThat(OrderStatus.labelOf(9)).isEqualTo("未知");
        // 终态只有 3/4/5：轮询靠它收口，把中间态算成终态会漏更新
        assertThat(OrderStatus.SETTLED.isFinal()).isTrue();
        assertThat(OrderStatus.CANCELLED.isFinal()).isTrue();
        assertThat(OrderStatus.REFUNDED.isFinal()).isTrue();
        assertThat(OrderStatus.PENDING.isFinal()).isFalse();
        assertThat(OrderStatus.COOKING.isFinal()).isFalse();
        assertThat(OrderStatus.READY.isFinal()).isFalse();

        assertThat(OrderItemStatus.labelOf(0)).isEqualTo("待制作");
        assertThat(OrderItemStatus.labelOf(1)).isEqualTo("制作中");
        assertThat(OrderItemStatus.labelOf(2)).isEqualTo("已出餐");
        assertThat(OrderItemStatus.labelOf(3)).isEqualTo("已退");
        assertThat(OrderItemStatus.labelOf(null)).isEqualTo("未知");

        assertThat(OrderSource.labelOf(1)).isEqualTo("扫码");
        assertThat(OrderSource.labelOf(2)).isEqualTo("前台");
        assertThat(OrderSource.labelOf(0)).isEqualTo("未知");
    }

    @Test
    @DisplayName("已取消/已退款只展示终态，不臆造时间：三个流转时间仍为 null")
    void terminalStatusesWithoutTimestamps() throws Exception {
        long tableId = seedTable(storeId, "A01", 2);
        String cancelled = seedOrder(tableId, "A01", 4, "12.00", "", LocalDateTime.now().minusDays(1),
                null, null, null);
        JsonNode data = customerOrder(cancelled, storeId, tableId);
        assertThat(data.get("statusLabel").asText()).isEqualTo("已取消");
        assertThat(data.get("acceptedAt").isNull()).isTrue();
        assertThat(data.get("readyAt").isNull()).isTrue();
        assertThat(data.get("settledAt").isNull()).isTrue();

        String refunded = seedOrder(tableId, "A01", 5, "12.00", "", LocalDateTime.now().minusDays(1),
                null, null, null);
        JsonNode refundedData = customerOrder(refunded, storeId, tableId);
        assertThat(refundedData.get("statusLabel").asText()).isEqualTo("已退款");
        assertThat(refundedData.get("settledAt").isNull()).isTrue();
    }

    // ---------------------------------------------------------------- 辅助

    private void assertParamError(String path, String token) throws Exception {
        var response = mockMvc.perform(get(path).header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
        assertThat(response.getStatus()).as("路径 %s 应 400", path).isEqualTo(400);
        assertThat(body(response).get("code").asInt()).as("路径 %s 应 4001", path).isEqualTo(4001);
    }

    private JsonNode customerOrder(String orderNo, long store, long table) throws Exception {
        var response = mockMvc.perform(get("/api/customer/order/" + orderNo)
                        .header("Authorization", "Bearer " + guestToken(store, table)))
                .andReturn().getResponse();
        assertThat(response.getStatus())
                .as("顾客查询应成功: %s", response.getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo(200);
        return body(response).get("data");
    }

    private long orderId(String orderNo) {
        Long id = jdbcTemplate.queryForObject("SELECT id FROM biz_order WHERE order_no = ?", Long.class, orderNo);
        assertThat(id).isNotNull();
        return id;
    }

    /**
     * 铺一张订单。门店<b>按 tableId 反查</b>而不是取当前用例的 storeId——
     * 测越权时要用「他店桌台 + 他店订单」，写死主门店会把越权用例测成正常用例。
     */
    private String seedOrder(long tableId, String tableNo, int status, String amount, String remark,
                             LocalDateTime createdAt, LocalDateTime acceptedAt, LocalDateTime readyAt,
                             LocalDateTime settledAt) {
        Long orderStoreId = jdbcTemplate.queryForObject(
                "SELECT store_id FROM dining_table WHERE id = ?", Long.class, tableId);
        String orderNo = storeCode + createdAt.format(DAY) + String.format("%04d", ORDER_SEQ.incrementAndGet());
        jdbcTemplate.update("INSERT INTO biz_order (order_no, store_id, table_id, table_no, source, status, "
                        + "guest_count, total_amount, discount_amount, pay_amount, remark, idempotent_key, "
                        + "accepted_at, ready_at, settled_at, created_at, updated_at, deleted) "
                        + "VALUES (?, ?, ?, ?, 1, ?, 2, ?, 0.00, ?, ?, ?, ?, ?, ?, ?, ?, 0)",
                orderNo, orderStoreId, tableId, tableNo, status, amount, amount, remark, key(orderNo),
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

    private static String key(String orderNo) {
        return "it-" + orderNo;
    }

    private static String text(LocalDateTime value) {
        return value == null ? null : value.format(DB_TIME);
    }

    private long seedStore(String code) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id IN (SELECT id FROM store WHERE store_code = ?)",
                code);
        jdbcTemplate.update("DELETE FROM store WHERE store_code = ?", code);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, "
                + "deleted) VALUES (?, 'I07 测试店', '', '', 1, 0, 0)", code);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, code);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        createdStores.add(id);
        return id;
    }

    private long seedTable(long storeId, String tableNo, int status) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ? AND table_no = ?", storeId, tableNo);
        jdbcTemplate.update("INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) "
                + "VALUES (?, ?, '测试区', ?, 4, 0)", storeId, tableNo, status);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM dining_table WHERE store_id = ? AND table_no = ? "
                + "AND deleted = 0", Long.class, storeId, tableNo);
        return id;
    }

    /** 为指定门店造一个店长账号：口令哈希从 manager01 复制，测试库里不出现任何明文口令。 */
    private String managerTokenFor(long storeId) throws Exception {
        String username = "m07_" + storeId + "_" + (System.nanoTime() % 1000);
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                + "status, deleted) SELECT ?, password, 'I07 店长', '', 'MANAGER', ?, 1, 0 FROM sys_user "
                + "WHERE username = 'manager01'", username, storeId);
        Long userId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        createdUsers.add(userId);
        return login(username, "Store@123");
    }

    private String hqToken() throws Exception {
        return login("admin", "Admin@123");
    }

    private String guestToken(long store, long table) throws Exception {
        String payload = objectMapper.writeValueAsString(
                Map.of("storeId", store, "tableId", table, "sig", qrSignUtil.sign(store, table)));
        var response = mockMvc.perform(post("/api/customer/guest-token")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andReturn().getResponse();
        assertThat(response.getStatus())
                .as("换访客令牌应成功: %s", response.getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo(200);
        return body(response).get("data").get("token").asText();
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

    private JsonNode body(MockHttpServletResponse response) throws Exception {
        return body(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode body(String json) throws Exception {
        return objectMapper.readTree(json);
    }

    private JsonNode body(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder)
            throws Exception {
        return body(mockMvc.perform(builder).andReturn().getResponse());
    }
}
