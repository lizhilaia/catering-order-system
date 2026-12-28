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
 * 销量预测契约测试（I-23）：最小二乘线性回归的两套拟合（回测前 11 天 / 最终全 14 天）、
 * 回测误差口径（MAE 三天全量、MAPE 只计真实值>0 日、某指标无正样本时该指标 mape 单独为 null）、
 * 有效历史天数不足与全 0 空态、缺数据日补 0、预测日期连续、负值截断、days 参数边界、
 * storeId 口径与权限（与 summary 一致）。summary 既有回归由 {@link ReportTest} 覆盖。
 *
 * <p>只写 {@code catering_order_test_iso}（REDIS_DB=1），每个用例自建门店与数据、@AfterEach 精确清理。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReportForecastTest {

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
    /** 历史窗口首日：today - 13，回归 x 轴原点（x=0），今日为 x=13，明天为 x=14。 */
    private LocalDate first;

    @BeforeEach
    void setUp() throws Exception {
        today = LocalDate.now();
        first = today.minusDays(13);
        storeA = seedStore("S23A");
        storeB = seedStore("S23B");
        emptyStore = seedStore("S23C");
        managerToken = tokenFor(storeA, "MANAGER", "manager01", "Store@123", "I23 店长A");
        storeManagerToken = tokenFor(storeB, "MANAGER", "manager01", "Store@123", "I23 店长B");
        cashierToken = tokenFor(storeA, "CASHIER", "cashier01", "Cashier@123", "I23 收银员");
        hqToken = tokenFor(0L, "HQ_ADMIN", "admin", "Admin@123", "I23 总部");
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

    // ------------------------------------------------------------------ 算法与回测

    @Test
    @DisplayName("满 14 天线性序列：订单量恒 1、净额 10(x+1)；全 14 天拟合 slope=10/intercept=10，外推 x=14..20 为 150..210")
    void linearSeriesForecastAndBacktest() throws Exception {
        long table = seedTable(storeA, "S23-A01");
        for (int x = 0; x < 14; x++) {
            seedDay(storeA, table, x, 1, String.valueOf(10 * (x + 1)));
        }

        MockHttpServletResponse response = call(managerToken, null, null);
        assertClean(response);
        JsonNode data = ok(response);

        assertThat(data.get("insufficient").asBoolean()).isFalse();
        assertThat(data.get("historyDays").asInt()).isEqualTo(14);
        assertThat(data.get("horizonDays").asInt()).isEqualTo(7);

        JsonNode history = data.get("history");
        assertThat(history).hasSize(14);
        assertThat(history.get(0).get("date").asText()).isEqualTo(first.toString());
        assertThat(history.get(13).get("date").asText()).isEqualTo(today.toString());
        assertThat(history.get(0).get("orderCount").asLong()).isEqualTo(1);
        assertThat(history.get(0).get("netRevenue").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(history.get(13).get("netRevenue").decimalValue()).isEqualByComparingTo("140.00");

        JsonNode forecast = data.get("forecast");
        assertThat(forecast).hasSize(7);
        assertThat(forecast.get(0).get("date").asText()).isEqualTo(today.plusDays(1).toString());
        assertThat(forecast.get(6).get("date").asText()).isEqualTo(today.plusDays(7).toString());
        assertThat(forecast.get(0).get("orderCount").asLong()).isEqualTo(1);
        // x=14：10 + 10×14 = 150.00；x=20：10 + 10×20 = 210.00
        assertThat(forecast.get(0).get("netRevenue").decimalValue()).isEqualByComparingTo("150.00");
        assertThat(forecast.get(6).get("netRevenue").decimalValue()).isEqualByComparingTo("210.00");

        JsonNode model = data.get("model");
        assertThat(model.get("name").asText()).isEqualTo("最小二乘线性回归");
        assertThat(model.get("description").asText()).contains("最小二乘").contains("14");
        JsonNode params = model.get("params");
        assertThat(params.get("historyDays").asInt()).isEqualTo(14);
        assertThat(params.get("xOriginOffset").asInt()).isZero();
        assertThat(params.get("backtestFitDays").asInt()).isEqualTo(11);
        assertThat(params.get("backtestHoldoutDays").asInt()).isEqualTo(3);
        assertThat(params.get("minValidDays").asInt()).isEqualTo(3);
        assertFit(params.get("orderCountAllFit"), "0.000000", "1.000000");
        assertFit(params.get("orderCountBacktestFit"), "0.000000", "1.000000");
        assertFit(params.get("netRevenueAllFit"), "10.000000", "10.000000");
        assertFit(params.get("netRevenueBacktestFit"), "10.000000", "10.000000");

        JsonNode accuracy = data.get("accuracy");
        assertThat(accuracy.get("mapeNetRevenue").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(accuracy.get("maeNetRevenue").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(accuracy.get("mapeOrderCount").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(accuracy.get("maeOrderCount").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(accuracy.get("sampleDays").asInt()).isEqualTo(3);
    }

    @Test
    @DisplayName("回测与最终拟合分离：前 11 天恒 100、最近 3 天实际 0/200/0 → MAE=100.00/0.67、MAPE=50.00/0.00；最终预测 74.73/72.31")
    void backtestErrorHandlingAndFitSeparation() throws Exception {
        long table = seedTable(storeA, "S23-A02");
        for (int x = 0; x <= 10; x++) {
            seedDay(storeA, table, x, 1, "100");
        }
        seedDay(storeA, table, 12, 1, "200");
        // x=11、x=13 无订单（缺数据日按 0）

        JsonNode data = ok(call(managerToken, null, null));
        assertThat(data.get("insufficient").asBoolean()).isFalse();

        JsonNode accuracy = data.get("accuracy");
        // 订单量：前 11 天恒 1 → 预测 x=11..13 各 1；实际 0/1/0 → MAE=(1+0+1)/3=0.67；MAPE 仅 actual>0 的 x=12：|1-1|/1=0 → 0.00
        assertThat(accuracy.get("maeOrderCount").decimalValue()).isEqualByComparingTo("0.67");
        assertThat(accuracy.get("mapeOrderCount").decimalValue()).isEqualByComparingTo("0.00");
        // 净额：前 11 天恒 100 → 预测各 100；实际 0/200/0 → MAE=(100+100+100)/3=100.00；MAPE 仅 x=12：|100-200|/200=50% → 50.00
        assertThat(accuracy.get("maeNetRevenue").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(accuracy.get("mapeNetRevenue").decimalValue()).isEqualByComparingTo("50.00");
        assertThat(accuracy.get("sampleDays").asInt()).isEqualTo(3);

        JsonNode params = data.get("model").get("params");
        // 回测拟合（x=0..10）：常数序列 slope=0，intercept=1 / 100
        assertFit(params.get("orderCountBacktestFit"), "0.000000", "1.000000");
        assertFit(params.get("netRevenueBacktestFit"), "0.000000", "100.000000");
        // 最终拟合（全 14 天）：订单量 slope=-154/3185=-0.048352、intercept=16.4/14=1.171429；
        // 净额 slope=-7700/3185=-2.417582、intercept=760/7=108.571429 → 与回测拟合明显不同
        assertFit(params.get("orderCountAllFit"), "-0.048352", "1.171429");
        assertFit(params.get("netRevenueAllFit"), "-2.417582", "108.571429");

        // 最终预测用全部 14 天外推：x=14 → 760/7 − 220×14/91 = 6800/91 = 74.7252… → 74.73；
        // x=15 → 6580/91 = 72.3076… → 72.31（若误用回测 11 天拟合会得到 100.00）
        JsonNode forecast = data.get("forecast");
        assertThat(forecast.get(0).get("netRevenue").decimalValue()).isEqualByComparingTo("74.73");
        assertThat(forecast.get(1).get("netRevenue").decimalValue()).isEqualByComparingTo("72.31");
    }

    @Test
    @DisplayName("MAPE 按指标单独为 null：最近 3 天均为全额退款订单（净额真实值全 0，订单量真实值全 1）→ mapeNetRevenue=null，accuracy 非 null")
    void mapeNullPerMetricWhenNoPositiveActual() throws Exception {
        long table = seedTable(storeA, "S23-A03");
        for (int x = 0; x <= 10; x++) {
            seedDay(storeA, table, x, 1, "100");
        }
        for (int x = 11; x <= 13; x++) {
            seedFullyRefundedDay(storeA, table, x, "50.00");
        }

        JsonNode data = ok(call(managerToken, null, null));
        assertThat(data.get("insufficient").asBoolean()).isFalse();
        // 有效历史天数 = 14（status=5 订单计入 S 的订单量，净额贡献 0）
        JsonNode history = data.get("history");
        assertThat(history.get(11).get("orderCount").asLong()).isEqualTo(1);
        assertThat(history.get(11).get("netRevenue").decimalValue()).isEqualByComparingTo("0.00");

        JsonNode accuracy = data.get("accuracy");
        assertThat(accuracy.isNull()).isFalse();
        // 净额：回测预测 100、实际全 0 → MAE=100.00；验证日无 actual>0 → mapeNetRevenue 单独为 null
        assertThat(accuracy.get("maeNetRevenue").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(accuracy.get("mapeNetRevenue").isNull()).isTrue();
        // 订单量：预测 1、实际全 1 → MAE=0.00、MAPE=0.00
        assertThat(accuracy.get("maeOrderCount").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(accuracy.get("mapeOrderCount").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(accuracy.get("sampleDays").asInt()).isEqualTo(3);
    }

    // ------------------------------------------------------------------ 空态与边界

    @Test
    @DisplayName("有效历史天数 < 3（仅 2 天有单）→ insufficient=true、forecast 全 0、accuracy=null、200，history 仍 14 天")
    void insufficientWhenValidDaysBelowThree() throws Exception {
        long table = seedTable(storeA, "S23-A04");
        seedDay(storeA, table, 0, 1, "100");
        seedDay(storeA, table, 1, 2, "50");

        MockHttpServletResponse response = call(managerToken, null, null);
        assertClean(response);
        JsonNode data = ok(response);
        assertThat(data.get("insufficient").asBoolean()).isTrue();
        assertThat(data.get("accuracy").isNull()).isTrue();
        assertThat(data.get("history")).hasSize(14);
        assertThat(data.get("history").get(0).get("netRevenue").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(data.get("history").get(1).get("netRevenue").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(data.get("history").get(2).get("orderCount").asLong()).isZero();

        JsonNode forecast = data.get("forecast");
        assertThat(forecast).hasSize(7);
        for (int i = 0; i < forecast.size(); i++) {
            assertThat(forecast.get(i).get("date").asText()).isEqualTo(today.plusDays(i + 1).toString());
            assertThat(forecast.get(i).get("orderCount").asLong()).isZero();
            assertThat(forecast.get(i).get("netRevenue").decimalValue()).isEqualByComparingTo("0.00");
        }
        JsonNode model = data.get("model");
        assertThat(model.get("name").asText()).isEqualTo("最小二乘线性回归");
        assertThat(model.get("params").get("orderCountAllFit").isNull()).isTrue();
        assertThat(model.get("params").get("netRevenueAllFit").isNull()).isTrue();
    }

    @Test
    @DisplayName("全 0 窗口（无结账订单门店）→ insufficient=true、forecast 全 0、accuracy=null、200")
    void insufficientWhenAllZero() throws Exception {
        MockHttpServletResponse response = call(hqToken, String.valueOf(emptyStore), null);
        assertClean(response);
        JsonNode data = ok(response);
        assertThat(data.get("scope").get("mode").asText()).isEqualTo("STORE");
        assertThat(data.get("scope").get("storeId").asLong()).isEqualTo(emptyStore);
        assertThat(data.get("insufficient").asBoolean()).isTrue();
        assertThat(data.get("accuracy").isNull()).isTrue();
        for (JsonNode day : data.get("history")) {
            assertThat(day.get("orderCount").asLong()).isZero();
            assertThat(day.get("netRevenue").decimalValue()).isEqualByComparingTo("0.00");
        }
        for (JsonNode day : data.get("forecast")) {
            assertThat(day.get("orderCount").asLong()).isZero();
            assertThat(day.get("netRevenue").decimalValue()).isEqualByComparingTo("0.00");
        }
    }

    @Test
    @DisplayName("缺数据日补 0、forecast 从明天起连续且长度=days；days=10/1/14 与默认 7")
    void missingDaysZeroFilledAndForecastDatesContinuous() throws Exception {
        long table = seedTable(storeA, "S23-A06");
        seedDay(storeA, table, 0, 1, "100");
        seedDay(storeA, table, 5, 1, "100");
        seedDay(storeA, table, 13, 1, "100");

        JsonNode defaults = ok(call(managerToken, null, null));
        assertThat(defaults.get("insufficient").asBoolean()).isFalse();
        JsonNode history = defaults.get("history");
        assertThat(history).hasSize(14);
        for (int i = 0; i < 14; i++) {
            assertThat(history.get(i).get("date").asText()).isEqualTo(first.plusDays(i).toString());
            long expected = (i == 0 || i == 5 || i == 13) ? 1 : 0;
            assertThat(history.get(i).get("orderCount").asLong()).isEqualTo(expected);
            assertThat(history.get(i).get("netRevenue").decimalValue())
                    .isEqualByComparingTo(expected == 1 ? "100.00" : "0.00");
        }
        assertThat(defaults.get("horizonDays").asInt()).isEqualTo(7);
        assertThat(defaults.get("forecast")).hasSize(7);

        JsonNode ten = ok(call(managerToken, null, "10"));
        assertThat(ten.get("horizonDays").asInt()).isEqualTo(10);
        assertThat(ten.get("forecast")).hasSize(10);
        for (int i = 0; i < 10; i++) {
            assertThat(ten.get("forecast").get(i).get("date").asText())
                    .isEqualTo(today.plusDays(i + 1).toString());
        }

        JsonNode one = ok(call(managerToken, null, "1"));
        assertThat(one.get("horizonDays").asInt()).isEqualTo(1);
        assertThat(one.get("forecast")).hasSize(1);
        assertThat(one.get("forecast").get(0).get("date").asText()).isEqualTo(today.plusDays(1).toString());

        JsonNode fourteen = ok(call(managerToken, null, "14"));
        assertThat(fourteen.get("forecast")).hasSize(14);
        assertThat(fourteen.get("forecast").get(13).get("date").asText())
                .isEqualTo(today.plusDays(14).toString());
    }

    @Test
    @DisplayName("负值截断：净额 140−10x 线性递减 → x=15 起原始外推为负，输出 0.00 且无 -0.00/NaN/Infinity")
    void negativePredictionsClippedToZero() throws Exception {
        long table = seedTable(storeA, "S23-A07");
        for (int x = 0; x < 14; x++) {
            seedDay(storeA, table, x, 1, String.valueOf(140 - 10 * x));
        }

        MockHttpServletResponse response = call(managerToken, null, null);
        assertClean(response);
        JsonNode data = ok(response);
        JsonNode params = data.get("model").get("params");
        assertFit(params.get("netRevenueAllFit"), "-10.000000", "140.000000");

        // x=14 → 140−140=0.00；x=15..20 → 负数截断为 0.00
        for (JsonNode day : data.get("forecast")) {
            assertThat(day.get("orderCount").asLong()).isGreaterThanOrEqualTo(0);
            assertThat(day.get("netRevenue").decimalValue()).isEqualByComparingTo("0.00");
            assertThat(day.get("netRevenue").decimalValue().signum()).isZero();
        }
        // 线性完全拟合：回测误差 0
        JsonNode accuracy = data.get("accuracy");
        assertThat(accuracy.get("maeNetRevenue").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(accuracy.get("mapeNetRevenue").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(accuracy.get("maeOrderCount").decimalValue()).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("days 边界：0 / 15 / -1 / abc 均 4001；1 与 14 为 200")
    void daysValidation() throws Exception {
        long table = seedTable(storeA, "S23-A08");
        seedDay(storeA, table, 0, 1, "100");
        seedDay(storeA, table, 1, 1, "100");
        seedDay(storeA, table, 2, 1, "100");

        assertThat(code(call(managerToken, null, "0"))).isEqualTo(4001);
        assertThat(code(call(managerToken, null, "15"))).isEqualTo(4001);
        assertThat(code(call(managerToken, null, "-1"))).isEqualTo(4001);
        assertThat(code(call(managerToken, null, "abc"))).isEqualTo(4001);
        assertThat(code(call(managerToken, null, "1"))).isZero();
        assertThat(code(call(managerToken, null, "14"))).isZero();
        assertThat(code(call(managerToken, null, "7"))).isZero();
    }

    // ------------------------------------------------------------------ 门店口径与权限

    @Test
    @DisplayName("storeId 口径与 summary 一致：店长本店 200/他店 403、总部 ALL 与单店、不存在门店 404、收银员 403、无令牌 401、非数字 4001")
    void storeScopeAndPermissionMatrix() throws Exception {
        long tableA = seedTable(storeA, "S23-A09");
        long tableB = seedTable(storeB, "S23-B09");
        for (int x = 0; x <= 2; x++) {
            seedDay(storeA, tableA, x, 1, "100");
            seedDay(storeB, tableB, x, 1, "50");
        }

        // 店长（storeA）：不传 storeId → 本店；传本店 → 200
        JsonNode own = ok(call(managerToken, null, null));
        assertThat(own.get("scope").get("mode").asText()).isEqualTo("STORE");
        assertThat(own.get("scope").get("storeId").asLong()).isEqualTo(storeA);
        assertThat(own.get("history").get(0).get("orderCount").asLong()).isEqualTo(1);
        assertThat(own.get("history").get(0).get("netRevenue").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(code(call(managerToken, String.valueOf(storeA), null))).isZero();

        // 店长传他店 → 拦截器 403，文案与 orders/tables/dishes/reviews/accounts 一致
        MockHttpServletResponse cross = call(managerToken, String.valueOf(storeB), null);
        assertThat(cross.getStatus()).isEqualTo(403);
        assertThat(code(cross)).isEqualTo(403);
        assertThat(body(cross).get("message").asText()).isEqualTo("无权访问其他门店的数据");
        // 二号店店长反向访问一号店同样 403
        MockHttpServletResponse reverse = call(storeManagerToken, String.valueOf(storeA), null);
        assertThat(reverse.getStatus()).isEqualTo(403);
        assertThat(body(reverse).get("message").asText()).isEqualTo("无权访问其他门店的数据");

        // 总部不传 storeId → ALL 跨店汇总：两店 x=0 合计 2 单 / 150.00
        JsonNode all = ok(call(hqToken, null, null));
        assertThat(all.get("scope").get("mode").asText()).isEqualTo("ALL");
        assertThat(all.get("scope").get("storeId").isNull()).isTrue();
        assertThat(all.get("history").get(0).get("orderCount").asLong()).isEqualTo(2);
        assertThat(all.get("history").get(0).get("netRevenue").decimalValue()).isEqualByComparingTo("150.00");

        // 总部传 storeId → 单店下钻
        JsonNode drill = ok(call(hqToken, String.valueOf(storeA), null));
        assertThat(drill.get("scope").get("mode").asText()).isEqualTo("STORE");
        assertThat(drill.get("scope").get("storeId").asLong()).isEqualTo(storeA);
        assertThat(drill.get("history").get(0).get("orderCount").asLong()).isEqualTo(1);
        assertThat(drill.get("history").get(0).get("netRevenue").decimalValue()).isEqualByComparingTo("100.00");

        // 总部传不存在门店 → 404
        MockHttpServletResponse missing = call(hqToken, "987654321", null);
        assertThat(missing.getStatus()).isEqualTo(404);
        assertThat(code(missing)).isEqualTo(404);

        // 收银员无 report:view → 403；无令牌 → 401；storeId 非数字 → 4001；空串视为未传 → 200
        MockHttpServletResponse cashier = call(cashierToken, null, null);
        assertThat(cashier.getStatus()).isEqualTo(403);
        assertThat(code(cashier)).isEqualTo(403);
        MockHttpServletResponse anonymous = call(null, null, null);
        assertThat(anonymous.getStatus()).isEqualTo(401);
        assertThat(code(anonymous)).isEqualTo(401);
        assertThat(code(call(managerToken, "abc", null))).isEqualTo(4001);
        JsonNode blank = ok(call(managerToken, "", null));
        assertThat(blank.get("scope").get("storeId").asLong()).isEqualTo(storeA);
    }

    // ------------------------------------------------------------------ 造数与断言辅助

    /**
     * 在窗口内第 {@code dayIndex} 天（x=0 为 today-13，x=13 为今日）造 {@code count} 笔已结账订单（status=3），
     * 每笔 pay_amount={@code payEach} 并配一条已支付记录（无退款，净额=pay_amount）。
     */
    private void seedDay(long storeId, long tableId, int dayIndex, int count, String payEach) {
        for (int i = 0; i < count; i++) {
            long orderId = seedOrder(storeId, tableId, "S23" + code(), 3, payEach, "0.00", payEach, at(dayIndex));
            seedPayment(storeId, orderId, 1, payEach);
        }
    }

    /** 全额退款日：status=5、pay_amount=amount、已通过退款=amount → orderCount 计入 1 单，netRevenue 贡献 0。 */
    private void seedFullyRefundedDay(long storeId, long tableId, int dayIndex, String amount) {
        long orderId = seedOrder(storeId, tableId, "S23" + code(), 5, amount, "0.00", amount, at(dayIndex));
        seedPayment(storeId, orderId, 1, amount);
        seedRefund(storeId, orderId, amount, 1);
    }

    private long seedStore(String code) {
        String storeCode = code + (System.nanoTime() % 100000);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, "
                + "store_id, deleted) VALUES (?, ?, '示例市示例区', '0551-00000000', 1, 0, 0)",
                storeCode, "I23 " + storeCode);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, storeCode);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        stores.add(id);
        return id;
    }

    private long seedTable(long storeId, String tableNo) {
        jdbcTemplate.update("INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) "
                + "VALUES (?, ?, 'I-23 预测区', 0, 4, 0)", storeId, tableNo);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM dining_table WHERE store_id = ? AND table_no = ?",
                Long.class, storeId, tableNo);
        tables.add(id);
        return id;
    }

    private long seedOrder(long storeId, long tableId, String orderNo, int status,
                           String total, String discount, String pay, LocalDateTime settledAt) {
        String tableNo = jdbcTemplate.queryForObject("SELECT table_no FROM dining_table WHERE id = ?",
                String.class, tableId);
        java.sql.Timestamp settled = java.sql.Timestamp.valueOf(settledAt.withNano(0));
        jdbcTemplate.update("INSERT INTO biz_order (order_no, store_id, table_id, table_no, source, status, "
                        + "guest_count, total_amount, discount_amount, pay_amount, remark, idempotent_key, "
                        + "created_at, updated_at, settled_at, deleted) "
                        + "VALUES (?, ?, ?, ?, 2, ?, 1, ?, ?, ?, '', ?, ?, ?, ?, 0)",
                orderNo, storeId, tableId, tableNo, status, new BigDecimal(total), new BigDecimal(discount),
                new BigDecimal(pay), "p23f-" + orderNo,
                java.sql.Timestamp.valueOf(settledAt.minusMinutes(30).withNano(0)),
                settled, settled);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM biz_order WHERE order_no = ?", Long.class, orderNo);
        orders.add(id);
        return id;
    }

    private void seedPayment(long storeId, long orderId, int status, String amount) {
        String orderNo = jdbcTemplate.queryForObject("SELECT order_no FROM biz_order WHERE id = ?",
                String.class, orderId);
        jdbcTemplate.update("INSERT INTO payment_record (pay_no, store_id, order_id, order_no, method, amount, "
                        + "status, operator_id, paid_at, created_at, updated_at, deleted) "
                        + "VALUES (?, ?, ?, ?, 3, ?, ?, 0, ?, NOW(), NOW(), 0)",
                "P23F" + System.nanoTime() + SEQ.incrementAndGet(), storeId, orderId, orderNo,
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
                        + "VALUES (?, ?, ?, ?, 0, 1, ?, '预测测试', ?, 0, 0, ?, '', ?, ?, 0)",
                "R23F" + System.nanoTime() + SEQ.incrementAndGet(), storeId, orderId, orderNo,
                new BigDecimal(amount), auditStatus, now, now, now);
    }

    private String tokenFor(long ownerStoreId, String role, String template, String password, String realName)
            throws Exception {
        // nanoTime 取模可能在同一次 setUp 的两次 manager 创建上碰撞（uk_username），补递增序号避免偶发 flake
        String username = "p23f_" + role.toLowerCase() + "_" + (System.nanoTime() % 100000)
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

    private MockHttpServletResponse call(String token, String storeId, String days) throws Exception {
        MockHttpServletRequestBuilder builder = get("/api/admin/report/forecast");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (storeId != null) {
            builder.param("storeId", storeId);
        }
        if (days != null) {
            builder.param("days", days);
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

    private void assertClean(MockHttpServletResponse response) throws Exception {
        String content = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(content).doesNotContain("NaN").doesNotContain("Infinity").doesNotContain("-0.00");
    }

    private void assertFit(JsonNode fit, String slope, String intercept) {
        assertThat(fit).isNotNull();
        assertThat(fit.get("slope").decimalValue()).isEqualByComparingTo(slope);
        assertThat(fit.get("intercept").decimalValue()).isEqualByComparingTo(intercept);
    }

    private LocalDateTime at(int dayIndex) {
        return first.plusDays(dayIndex).atTime(12, 15);
    }

    private String code() {
        return today.format(DAY) + String.format("%04d", SEQ.incrementAndGet());
    }
}
