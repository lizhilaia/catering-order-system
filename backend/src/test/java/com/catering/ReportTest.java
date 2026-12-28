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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 统计报表契约测试（I-15）：口径、两条时段恒等式、三方核对、门店口径（与 DishStoreGuard 的差异）、
 * 参数分支（拦截器 403 / 参数绑定 4001 / 服务层 4001）、空值与时间窗边界。
 *
 * <p>只写 {@code catering_order_test_iso}（REDIS_DB=1），每个用例自建门店与数据、@AfterEach 精确清理。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReportTest {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final AtomicInteger SEQ = new AtomicInteger(0);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final List<Long> stores = new ArrayList<>();
    private final Set<Long> orders = new LinkedHashSet<>();
    private final List<Long> users = new ArrayList<>();
    private final List<Long> tables = new ArrayList<>();

    private long storeA;
    private long storeB;
    private long emptyStore;
    private String managerToken;
    private String storeManagerToken;
    private String cashierToken;
    private String hqToken;
    private LocalDate today;

    @BeforeEach
    void setUp() throws Exception {
        today = LocalDate.now();
        storeA = seedStore("S15A");
        storeB = seedStore("S15B");
        emptyStore = seedStore("S15C");
        managerToken = tokenFor(storeA, "MANAGER", "manager01", "Store@123", "I15 店长A");
        storeManagerToken = tokenFor(storeB, "MANAGER", "manager01", "Store@123", "I15 店长B");
        cashierToken = tokenFor(storeA, "CASHIER", "cashier01", "Cashier@123", "I15 收银员");
        hqToken = tokenFor(0L, "HQ_ADMIN", "admin", "Admin@123", "I15 总部");
    }

    @AfterEach
    void tearDown() {
        for (Long orderId : orders) {
            jdbcTemplate.update("DELETE FROM refund_item WHERE refund_id IN "
                    + "(SELECT id FROM refund_record WHERE order_id = ?)", orderId);
            jdbcTemplate.update("DELETE FROM refund_record WHERE order_id = ?", orderId);
            jdbcTemplate.update("DELETE FROM payment_record WHERE order_id = ?", orderId);
            jdbcTemplate.update("DELETE FROM order_item WHERE order_id = ?", orderId);
            jdbcTemplate.update("DELETE FROM biz_order WHERE id = ?", orderId);
        }
        for (Long tableId : tables) {
            jdbcTemplate.update("DELETE FROM dining_table WHERE id = ?", tableId);
        }
        for (Long storeId : stores) {
            jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM store WHERE id = ?", storeId);
        }
        for (Long userId : users) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        orders.clear();
        tables.clear();
        stores.clear();
        users.clear();
    }

    // ------------------------------------------------------------------ 口径与核对

    @Test
    @DisplayName("汇总与订单表一致：毛额=Σpay_amount，退款只扣已通过，净额=毛−退，且三方（订单/支付/退款）逐项相等")
    void summaryMatchesOrdersPaymentsAndRefunds() throws Exception {
        long table = seedTable(storeA, "S15-A01");
        long paid = seedOrder(storeA, table, "S15" + code(), 3, "100.00", "10.00", "90.00", at(10));
        long paid2 = seedOrder(storeA, table, "S15" + code(), 3, "50.00", "0.00", "50.00", at(11));
        seedPayment(storeA, paid, 1, "90.00");
        seedPayment(storeA, paid2, 1, "50.00");
        seedRefund(storeA, paid, "10.00", 1);
        seedRefund(storeA, paid2, "5.00", 2);   // 已驳回不计

        JsonNode data = ok(call(managerToken, null, null, null, null));
        JsonNode kpi = data.get("kpi");

        assertThat(kpi.get("grossRevenue").decimalValue()).isEqualByComparingTo("140.00");
        assertThat(kpi.get("refundAmount").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(kpi.get("netRevenue").decimalValue()).isEqualByComparingTo("130.00");
        assertThat(kpi.get("discountAmount").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(kpi.get("orderCount").asLong()).isEqualTo(2);
        assertThat(kpi.get("refundedOrderCount").asLong()).isEqualTo(1);
        assertThat(kpi.get("pendingRefundAmount").decimalValue()).isEqualByComparingTo("0.00");

        // 手工核对：订单表 / 支付表 / 退款表三方（SQL 直接查库，不复用服务实现）
        BigDecimal paySum = jdbcTemplate.queryForObject("SELECT COALESCE(SUM(amount),0) FROM payment_record "
                + "WHERE store_id = ? AND status = 1 AND deleted = 0", BigDecimal.class, storeA);
        assertThat(paySum).isEqualByComparingTo("140.00");
        assertThat(kpi.get("grossRevenue").decimalValue()).isEqualByComparingTo(paySum);
        BigDecimal refundSum = jdbcTemplate.queryForObject("SELECT COALESCE(SUM(amount),0) FROM refund_record "
                + "WHERE store_id = ? AND audit_status = 1 AND deleted = 0", BigDecimal.class, storeA);
        assertThat(kpi.get("refundAmount").decimalValue()).isEqualByComparingTo(refundSum);
        assertThat(kpi.get("netRevenue").decimalValue())
                .isEqualByComparingTo(kpi.get("grossRevenue").decimalValue().subtract(refundSum));
    }

    @Test
    @DisplayName("status=5（整单已退款）纳入统计：毛额含其 pay_amount、退款含其退款、净额贡献为 0")
    void fullyRefundedOrderContributesZeroNet() throws Exception {
        long table = seedTable(storeA, "S15-A02");
        long refunded = seedOrder(storeA, table, "S15" + code(), 5, "40.00", "0.00", "40.00", at(12));
        seedPayment(storeA, refunded, 1, "40.00");
        seedRefund(storeA, refunded, "40.00", 1);

        JsonNode kpi = ok(call(managerToken, null, null, null, null)).get("kpi");
        assertThat(kpi.get("grossRevenue").decimalValue()).isEqualByComparingTo("40.00");
        assertThat(kpi.get("refundAmount").decimalValue()).isEqualByComparingTo("40.00");
        assertThat(kpi.get("netRevenue").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(kpi.get("orderCount").asLong()).isEqualTo(1);
        assertThat(kpi.get("refundedOrderCount").asLong()).isEqualTo(1);
    }

    @Test
    @DisplayName("待审核退款不扣净额，单独出现在 pendingRefundAmount；已驳回两处都不计")
    void pendingRefundIsReportedButNotDeducted() throws Exception {
        long table = seedTable(storeA, "S15-A03");
        long order = seedOrder(storeA, table, "S15" + code(), 3, "80.00", "0.00", "80.00", at(13));
        seedPayment(storeA, order, 1, "80.00");
        seedRefund(storeA, order, "30.00", 0);
        seedRefund(storeA, order, "20.00", 2);

        JsonNode kpi = ok(call(managerToken, null, null, null, null)).get("kpi");
        assertThat(kpi.get("grossRevenue").decimalValue()).isEqualByComparingTo("80.00");
        assertThat(kpi.get("netRevenue").decimalValue()).isEqualByComparingTo("80.00");
        assertThat(kpi.get("refundAmount").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(kpi.get("pendingRefundAmount").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(kpi.get("refundedOrderCount").asLong()).isZero();
    }

    @Test
    @DisplayName("已取消订单只进 cancelledCount（按 created_at），不进营业额/订单量/时段恒等式")
    void cancelledOrderOnlyCountedByCreatedAt() throws Exception {
        long table = seedTable(storeA, "S15-A04");
        long paid = seedOrder(storeA, table, "S15" + code(), 3, "60.00", "0.00", "60.00", at(14));
        seedPayment(storeA, paid, 1, "60.00");
        seedCancelled(storeA, table, "S15" + code());

        JsonNode data = ok(call(managerToken, null, null, null, null));
        assertThat(data.get("kpi").get("cancelledCount").asLong()).isEqualTo(1);
        assertThat(data.get("kpi").get("orderCount").asLong()).isEqualTo(1);
        assertThat(data.get("kpi").get("grossRevenue").decimalValue()).isEqualByComparingTo("60.00");
        assertThat(sumHours(data, "orderCount")).isEqualByComparingTo(new BigDecimal("1"));
    }

    @Test
    @DisplayName("两条时段恒等式成立：Σhours.revenue = 毛额、Σhours.orderCount = 订单量；24 桶且空桶补 0")
    void hoursIdentityHoldsWith24Buckets() throws Exception {
        long table = seedTable(storeA, "S15-A05");
        long first = seedOrder(storeA, table, "S15" + code(), 3, "30.00", "0.00", "30.00", at(9));
        long second = seedOrder(storeA, table, "S15" + code(), 3, "70.00", "0.00", "70.00", at(9));
        seedPayment(storeA, first, 1, "30.00");
        seedPayment(storeA, second, 1, "70.00");

        JsonNode data = ok(call(managerToken, null, null, null, null));
        JsonNode hours = data.get("hours");
        assertThat(hours).hasSize(24);
        assertThat(hours.get(0).get("hour").asInt()).isZero();
        assertThat(hours.get(23).get("hour").asInt()).isEqualTo(23);
        assertThat(hours.get(9).get("orderCount").asLong()).isEqualTo(2);
        assertThat(hours.get(9).get("revenue").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(sumHours(data, "revenue"))
                .isEqualByComparingTo(data.get("kpi").get("grossRevenue").decimalValue());
        assertThat(sumHours(data, "orderCount"))
                .isEqualByComparingTo(new BigDecimal(data.get("kpi").get("orderCount").asLong()));
    }

    @Test
    @DisplayName("菜品排行：排除已退明细、按 dish_id 跨规格合并、名称取明细快照（不 join dish 表）")
    void topDishesExcludeRefundedItemsAndUseSnapshotName() throws Exception {
        long table = seedTable(storeA, "S15-A06");
        long order = seedOrder(storeA, table, "S15" + code(), 3, "100.00", "0.00", "100.00", at(15));
        seedPayment(storeA, order, 1, "100.00");
        // 同一菜品两个规格，合并；其中一行为已退，不计
        addItem(storeA, order, "快照菜名", 9001L, 2, "40.00", 2);
        addItem(storeA, order, "快照菜名", 9001L, 3, "60.00", 3);
        addItem(storeA, order, "另一道菜", 9002L, 1, "12.00", 2);

        JsonNode dishes = ok(call(managerToken, null, null, null, null)).get("topDishes");
        assertThat(dishes).hasSize(2);
        assertThat(dishes.get(0).get("dishId").asLong()).isEqualTo(9001L);
        assertThat(dishes.get(0).get("dishName").asText()).isEqualTo("快照菜名");
        assertThat(dishes.get(0).get("quantity").asLong()).isEqualTo(2);
        assertThat(dishes.get(0).get("amount").decimalValue()).isEqualByComparingTo("40.00");
    }

    @Test
    @DisplayName("排行两种口径：默认按销量、sort=amount 按折前金额，排序结果可切换")
    void topDishesSortBySalesOrAmount() throws Exception {
        long table = seedTable(storeA, "S15-A07");
        long order = seedOrder(storeA, table, "S15" + code(), 3, "120.00", "0.00", "120.00", at(16));
        seedPayment(storeA, order, 1, "120.00");
        addItem(storeA, order, "多份便宜菜", 9101L, 5, "30.00", 2);
        addItem(storeA, order, "一份贵菜", 9102L, 1, "90.00", 2);

        JsonNode bySales = ok(call(managerToken, null, null, null, null)).get("topDishes");
        assertThat(bySales.get(0).get("dishId").asLong()).isEqualTo(9101L);

        JsonNode byAmount = ok(call(managerToken, null, null, null, "amount")).get("topDishes");
        assertThat(byAmount.get(0).get("dishId").asLong()).isEqualTo(9102L);
        assertThat(byAmount.get(1).get("dishId").asLong()).isEqualTo(9101L);
    }

    // ------------------------------------------------------------------ 门店与权限

    @Test
    @DisplayName("店长只看本店：带他店 storeId 被拦截器 403，不泄露数据")
    void managerCannotReadOtherStore() throws Exception {
        long tableA = seedTable(storeA, "S15-A08");
        long paid = seedOrder(storeA, tableA, "S15" + code(), 3, "25.00", "0.00", "25.00", at(17));
        seedPayment(storeA, paid, 1, "25.00");
        long tableB = seedTable(storeB, "S15-B08");
        long other = seedOrder(storeB, tableB, "S15" + code(), 3, "99.00", "0.00", "99.00", at(17));
        seedPayment(storeB, other, 1, "99.00");

        JsonNode own = ok(call(managerToken, null, null, null, null));
        assertThat(own.get("scope").get("mode").asText()).isEqualTo("STORE");
        assertThat(own.get("scope").get("storeId").asLong()).isEqualTo(storeA);
        assertThat(own.get("kpi").get("grossRevenue").decimalValue()).isEqualByComparingTo("25.00");

        MockHttpServletResponse forbidden = call(managerToken, String.valueOf(storeB), null, null, null);
        assertThat(forbidden.getStatus()).isEqualTo(403);
        assertThat(body(forbidden).get("code").asInt()).isEqualTo(403);

        // 用店长 B 的令牌下钻自己的店，互不影响
        JsonNode b = ok(call(storeManagerToken, String.valueOf(storeB), null, null, null));
        assertThat(b.get("kpi").get("grossRevenue").decimalValue()).isEqualByComparingTo("99.00");
    }

    @Test
    @DisplayName("参数分支：storeId=abc → 4001（参数绑定）、storeId 为空串 → 视为未传取令牌门店 200")
    void storeIdParameterBranches() throws Exception {
        long table = seedTable(storeA, "S15-A09");
        long paid = seedOrder(storeA, table, "S15" + code(), 3, "12.00", "0.00", "12.00", at(18));
        seedPayment(storeA, paid, 1, "12.00");

        MockHttpServletResponse bad = call(managerToken, "abc", null, null, null);
        assertThat(bad.getStatus()).isEqualTo(400);
        assertThat(body(bad).get("code").asInt()).isEqualTo(4001);

        MockHttpServletResponse blank = call(managerToken, "", null, null, null);
        assertThat(blank.getStatus()).isEqualTo(200);
        JsonNode data = body(blank).get("data");
        assertThat(data.get("scope").get("storeId").asLong()).isEqualTo(storeA);
        assertThat(data.get("kpi").get("grossRevenue").decimalValue()).isEqualByComparingTo("12.00");
    }

    @Test
    @DisplayName("总部：不传 storeId 为跨店汇总且列全部门店（零营业补 0），传 storeId 为单店下钻")
    void hqAllModeAndDrillDown() throws Exception {
        long tableA = seedTable(storeA, "S15-A10");
        long paid = seedOrder(storeA, tableA, "S15" + code(), 3, "70.00", "0.00", "70.00", at(19));
        seedPayment(storeA, paid, 1, "70.00");
        long tableB = seedTable(storeB, "S15-B10");
        long paidB = seedOrder(storeB, tableB, "S15" + code(), 3, "30.00", "0.00", "30.00", at(19));
        seedPayment(storeB, paidB, 1, "30.00");

        JsonNode all = ok(call(hqToken, null, null, null, null));
        assertThat(all.get("scope").get("mode").asText()).isEqualTo("ALL");
        Map<Long, JsonNode> byStore = new java.util.HashMap<>();
        for (JsonNode row : all.get("stores")) {
            byStore.put(row.get("storeId").asLong(), row);
        }
        assertThat(byStore).containsKeys(storeA, storeB, emptyStore);
        assertThat(byStore.get(storeA).get("grossRevenue").decimalValue()).isEqualByComparingTo("70.00");
        assertThat(byStore.get(storeB).get("grossRevenue").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(byStore.get(emptyStore).get("netRevenue").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(byStore.get(emptyStore).get("orderCount").asLong()).isZero();
        // 汇总 = stores[] 各门店之和（含库里其他门店的存量数据，逐行求和比对，不假设库是空的）
        BigDecimal sum = BigDecimal.ZERO;
        for (JsonNode row : all.get("stores")) {
            sum = sum.add(row.get("grossRevenue").decimalValue());
        }
        assertThat(all.get("kpi").get("grossRevenue").decimalValue()).isEqualByComparingTo(sum);

        JsonNode drill = ok(call(hqToken, String.valueOf(storeB), null, null, null));
        assertThat(drill.get("scope").get("mode").asText()).isEqualTo("STORE");
        assertThat(drill.get("scope").get("storeId").asLong()).isEqualTo(storeB);
        assertThat(drill.get("kpi").get("grossRevenue").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(drill.get("stores")).isEmpty();
    }

    @Test
    @DisplayName("总部下钻不存在/已软删门店 → 404；参数顺序：401 → 403（收银员）→ 门店/参数校验")
    void drillDownUnknownStoreAndPermission() throws Exception {
        MockHttpServletResponse missing = call(hqToken, "99999999", null, null, null);
        assertThat(missing.getStatus()).isEqualTo(404);
        assertThat(body(missing).get("code").asInt()).isEqualTo(404);

        MockHttpServletResponse anonymous = mockMvc.perform(get("/api/admin/report/summary"))
                .andReturn().getResponse();
        assertThat(anonymous.getStatus()).isEqualTo(401);

        MockHttpServletResponse cashier = call(cashierToken, null, null, null, null);
        assertThat(cashier.getStatus()).isEqualTo(403);
        assertThat(body(cashier).get("code").asInt()).isEqualTo(403);
    }

    // ------------------------------------------------------------------ 时间窗与空值

    @Test
    @DisplayName("时间窗：默认今日；from>to、跨度 93 天、日期格式错、sort 非法均 4001；92 天通过")
    void rangeAndSortValidation() throws Exception {
        JsonNode defaults = ok(call(managerToken, null, null, null, null));
        assertThat(defaults.get("range").get("from").asText()).isEqualTo(today.toString());
        assertThat(defaults.get("range").get("to").asText()).isEqualTo(today.toString());
        assertThat(defaults.get("range").get("days").asInt()).isEqualTo(1);

        assertThat(code(call(managerToken, null, today.toString(), today.minusDays(1).toString(), null)))
                .isEqualTo(4001);
        assertThat(code(call(managerToken, null, today.minusDays(92).toString(), today.toString(), null)))
                .isEqualTo(4001);
        JsonNode border = ok(call(managerToken, null, today.minusDays(91).toString(), today.toString(), null));
        assertThat(border.get("range").get("days").asInt()).isEqualTo(92);

        assertThat(code(call(managerToken, null, "2026/12/05", today.toString(), null))).isEqualTo(4001);
        assertThat(code(call(managerToken, null, null, null, "price"))).isEqualTo(4001);
    }

    @Test
    @DisplayName("时间窗边界：settled_at 恰为 00:00:00 计入，恰为次日 00:00:00 排除")
    void windowBoundaryIsHalfOpen() throws Exception {
        long table = seedTable(storeA, "S15-A11");
        long inWindow = seedOrder(storeA, table, "S15" + code(), 3, "10.00", "0.00", "10.00",
                today.atStartOfDay());
        long outWindow = seedOrder(storeA, table, "S15" + code(), 3, "20.00", "0.00", "20.00",
                today.plusDays(1).atStartOfDay());
        seedPayment(storeA, inWindow, 1, "10.00");
        seedPayment(storeA, outWindow, 1, "20.00");

        JsonNode data = ok(call(managerToken, null, today.toString(), today.toString(), null));
        assertThat(data.get("kpi").get("grossRevenue").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(data.get("kpi").get("orderCount").asLong()).isEqualTo(1);
    }

    @Test
    @DisplayName("空窗口：200 + 全 0 + 24 个零桶 + 空排行；总部 ALL 仍列全部门店")
    void emptyWindowReturnsZeros() throws Exception {
        long table = seedTable(storeA, "S15-A12");
        long paid = seedOrder(storeA, table, "S15" + code(), 3, "50.00", "0.00", "50.00", today.minusDays(10).atTime(10, 0));
        seedPayment(storeA, paid, 1, "50.00");

        JsonNode data = ok(call(managerToken, null, today.toString(), today.toString(), null));
        JsonNode kpi = data.get("kpi");
        assertThat(kpi.get("grossRevenue").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(kpi.get("netRevenue").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(kpi.get("orderCount").asLong()).isZero();
        assertThat(kpi.get("cancelledCount").asLong()).isZero();
        assertThat(data.get("hours")).hasSize(24);
        assertThat(sumHours(data, "revenue")).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(data.get("topDishes")).isEmpty();

        JsonNode all = ok(call(hqToken, null, today.toString(), today.toString(), null));
        assertThat(all.get("stores")).isNotEmpty();
    }

    // ------------------------------------------------------------------ 造数与断言辅助

    private long seedStore(String code) {
        String storeCode = code + (System.nanoTime() % 100000);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, "
                + "store_id, deleted) VALUES (?, ?, '示例市示例区', '0551-00000000', 1, 0, 0)",
                storeCode, "I15 " + storeCode);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, storeCode);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        stores.add(id);
        return id;
    }

    private long seedTable(long storeId, String tableNo) {
        jdbcTemplate.update("INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) "
                + "VALUES (?, ?, 'I-15 报表区', 0, 4, 0)", storeId, tableNo);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM dining_table WHERE store_id = ? AND table_no = ?",
                Long.class, storeId, tableNo);
        tables.add(id);
        return id;
    }

    private long seedOrder(long storeId, long tableId, String orderNo, int status,
                           String total, String discount, String pay, LocalDateTime settledAt) {
        String tableNo = jdbcTemplate.queryForObject("SELECT table_no FROM dining_table WHERE id = ?",
                String.class, tableId);
        java.sql.Timestamp settled = settledAt == null ? null
                : java.sql.Timestamp.valueOf(settledAt.withNano(0));
        jdbcTemplate.update("INSERT INTO biz_order (order_no, store_id, table_id, table_no, source, status, "
                        + "guest_count, total_amount, discount_amount, pay_amount, remark, idempotent_key, "
                        + "created_at, updated_at, settled_at, deleted) "
                        + "VALUES (?, ?, ?, ?, 2, ?, 1, ?, ?, ?, '', ?, ?, ?, ?, 0)",
                orderNo, storeId, tableId, tableNo, status, new BigDecimal(total), new BigDecimal(discount),
                new BigDecimal(pay), "p15r-" + orderNo,
                java.sql.Timestamp.valueOf(settledAt.minusMinutes(30).withNano(0)),
                java.sql.Timestamp.valueOf(settledAt.withNano(0)), settled);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM biz_order WHERE order_no = ?", Long.class, orderNo);
        orders.add(id);
        return id;
    }

    /** 已取消订单：没有 settled_at，created_at 落在窗口内。 */
    private void seedCancelled(long storeId, long tableId, String orderNo) {
        String tableNo = jdbcTemplate.queryForObject("SELECT table_no FROM dining_table WHERE id = ?",
                String.class, tableId);
        java.sql.Timestamp now = java.sql.Timestamp.valueOf(LocalDateTime.now().withNano(0));
        jdbcTemplate.update("INSERT INTO biz_order (order_no, store_id, table_id, table_no, source, status, "
                        + "guest_count, total_amount, discount_amount, pay_amount, remark, idempotent_key, "
                        + "created_at, updated_at, settled_at, deleted) "
                        + "VALUES (?, ?, ?, ?, 2, 4, 1, 0.00, 0.00, 0.00, '', ?, ?, ?, NULL, 0)",
                orderNo, storeId, tableId, tableNo, "p15r-" + orderNo, now, now);
        orders.add(jdbcTemplate.queryForObject("SELECT id FROM biz_order WHERE order_no = ?", Long.class, orderNo));
    }

    private void addItem(long storeId, long orderId, String dishName, long dishId,
                         int quantity, String amount, int status) {
        String orderNo = jdbcTemplate.queryForObject("SELECT order_no FROM biz_order WHERE id = ?",
                String.class, orderId);
        jdbcTemplate.update("INSERT INTO order_item (store_id, order_id, order_no, dish_id, dish_name, sku_id, "
                        + "sku_name, price, quantity, amount, remark, status, deleted) "
                        + "VALUES (?, ?, ?, ?, ?, 0, '', ?, ?, ?, '', ?, 0)",
                storeId, orderId, orderNo, dishId, dishName,
                new BigDecimal(amount).divide(BigDecimal.valueOf(quantity), 2, java.math.RoundingMode.HALF_UP),
                quantity, new BigDecimal(amount), status);
    }

    private void seedPayment(long storeId, long orderId, int status, String amount) {
        String orderNo = jdbcTemplate.queryForObject("SELECT order_no FROM biz_order WHERE id = ?",
                String.class, orderId);
        jdbcTemplate.update("INSERT INTO payment_record (pay_no, store_id, order_id, order_no, method, amount, "
                        + "status, operator_id, paid_at, created_at, updated_at, deleted) "
                        + "VALUES (?, ?, ?, ?, 3, ?, ?, 0, ?, NOW(), NOW(), 0)",
                "P15R" + System.nanoTime() + SEQ.incrementAndGet(), storeId, orderId, orderNo,
                new BigDecimal(amount), status,
                status == 1 ? java.sql.Timestamp.valueOf(LocalDateTime.now().withNano(0)) : null);
    }

    private void seedRefund(long storeId, long orderId, String amount, int auditStatus) {
        String orderNo = jdbcTemplate.queryForObject("SELECT order_no FROM biz_order WHERE id = ?",
                String.class, orderId);
        java.sql.Timestamp now = java.sql.Timestamp.valueOf(LocalDateTime.now().withNano(0));
        jdbcTemplate.update("INSERT INTO refund_record (refund_no, store_id, order_id, order_no, payment_id, "
                        + "refund_type, amount, reason, audit_status, apply_user_id, audit_user_id, audit_at, "
                        + "audit_remark, created_at, updated_at, deleted) "
                        + "VALUES (?, ?, ?, ?, 0, 1, ?, '报表测试', ?, 0, 0, ?, '', ?, ?, 0)",
                "R15R" + System.nanoTime() + SEQ.incrementAndGet(), storeId, orderId, orderNo,
                new BigDecimal(amount), auditStatus, now, now, now);
    }

    private String tokenFor(long ownerStoreId, String role, String template, String password, String realName)
            throws Exception {
        // nanoTime 取模可能在同一次 setUp 的两次 manager 创建上碰撞（uk_username），补递增序号避免偶发 flake
        String username = "p15r_" + role.toLowerCase() + "_" + (System.nanoTime() % 100000)
                + "_" + SEQ.incrementAndGet();
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                        + "status, deleted) SELECT ?, password, ?, '', ?, ?, 1, 0 FROM sys_user WHERE username = ?",
                username, realName, role, ownerStoreId, template);
        Long userId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        users.add(userId);
        return login(username, password);
    }

    private String login(String username, String password) throws Exception {
        String payload = objectMapper.writeValueAsString(Map.of("username", username, "password", password));
        String content = mockMvc.perform(post("/api/auth/login")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(payload))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode data = objectMapper.readTree(content).get("data");
        assertThat(data).as("登录应成功: %s", content).isNotNull();
        return data.get("token").asText();
    }

    private MockHttpServletResponse call(String token, String storeId, String from, String to, String sort)
            throws Exception {
        MockHttpServletRequestBuilder builder = get("/api/admin/report/summary");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (storeId != null) {
            builder.param("storeId", storeId);
        }
        if (from != null) {
            builder.param("dateFrom", from);
        }
        if (to != null) {
            builder.param("dateTo", to);
        }
        if (sort != null) {
            builder.param("sort", sort);
        }
        return mockMvc.perform(builder).andReturn().getResponse();
    }

    private JsonNode ok(MockHttpServletResponse response) throws Exception {
        String content = response.getContentAsString(StandardCharsets.UTF_8);
        JsonNode body = objectMapper.readTree(content);
        assertThat(response.getStatus()).as("应成功: %s", content).isEqualTo(200);
        assertThat(body.get("code").asInt()).as(content).isZero();
        return body.get("data");
    }

    private JsonNode body(MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private int code(MockHttpServletResponse response) throws Exception {
        return body(response).get("code").asInt();
    }

    private BigDecimal sumHours(JsonNode data, String field) {
        BigDecimal sum = BigDecimal.ZERO;
        for (JsonNode hour : data.get("hours")) {
            sum = sum.add(new BigDecimal(hour.get(field).asText()));
        }
        return sum;
    }

    private LocalDateTime at(int hour) {
        return today.atTime(hour, 15);
    }

    private String code() {
        return today.format(DAY) + String.format("%04d", SEQ.incrementAndGet());
    }
}