package com.catering;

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
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
 * 会员储值支付 / 退款回补 / 交班与报表口径契约测试（I-24）。
 *
 * <h3>锁住的语义</h3>
 * <ul>
 *   <li>余额支付（method=5）：同事务条件扣减余额、写 payment_record（method=5、PAID）、PAY 流水（金额=应收实付、balance_after）、
 *       日志；订单 3、桌台 4、推送与即时支付一致；优惠后按应收实付扣款；</li>
 *   <li>余额不足 4001 且无脏数据（一单事务全回滚：订单/桌台/余额/流水/支付单/日志均不变）；</li>
 *   <li>会员不存在/停用/他店 4001「会员不存在或已停用」；缺 memberId 4001「请选择会员」；method≠5 忽略 memberId 不扣余额；</li>
 *   <li>并发两单同一会员：条件更新兜底，一成一败、余额非负、只产生一条 PAY 流水；</li>
 *   <li>退款回补：现金/微信单不受影响；会员储值单的直接执行与审核通过、整单与单品都在库存回补后回补余额与 total_pay，
 *       写 REFUND 流水（含 order_no / refund_no / balance_after）；查不到 PAY 流水 5000 回滚（退款单/明细/库存均不变）；</li>
 *   <li>交班：method=5 不计入 cash/online，但仍计入 orderCount；methods[] 自动含「会员储值」行；matched 仍 true；</li>
 *   <li>报表：营业额按订单 pay_amount，含储值支付订单；</li>
 *   <li>权限：无令牌 401、总部 403、带 storeId 参数/头 4001。</li>
 * </ul>
 *
 * <p>只写测试库 {@code catering_order_test_iso}，每个用例自建门店/账号/会员/订单，{@link #cleanUp()} 精确清理。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MemberSettleTest {

    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redis;

    @MockBean
    private PushService pushService;

    private long storeA;
    private long storeB;
    private String storeCode;
    private String cashierToken;
    private String cashierName;
    private long cashierId;
    private String managerToken;
    private String hqToken;
    private final List<Long> createdStores = new ArrayList<>();
    private final List<Long> createdUsers = new ArrayList<>();
    private final List<String> createdStockKeys = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        String suffix = String.valueOf(System.nanoTime() % 100_000);
        storeCode = "S24S" + suffix;
        storeA = seedStore(storeCode, "I-24 储值测试甲店");
        storeB = seedStore("S24T" + suffix, "I-24 储值测试乙店");
        Credential cashier = tokenFor(storeA, "CASHIER", "cashier01", "Cashier@123", "I24 储值收银员");
        cashierToken = cashier.token();
        cashierId = cashier.id();
        cashierName = "I24 储值收银员";
        managerToken = tokenFor(storeA, "MANAGER", "manager01", "Store@123", "I24 储值店长").token();
        hqToken = hqToken();
    }

    @AfterEach
    void cleanUp() {
        for (Long store : createdStores) {
            jdbcTemplate.update("DELETE FROM member_transaction WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM member WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM refund_item WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM refund_record WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM shift_record WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM operation_log WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM payment_record WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM order_item WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM biz_order WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM dish_sku WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM dish WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM store WHERE id = ?", store);
        }
        for (Long userId : createdUsers) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        for (String key : createdStockKeys) {
            redis.delete(key);
        }
        createdStores.clear();
        createdUsers.clear();
        createdStockKeys.clear();
    }

    // ------------------------------------------------------------------ 余额支付

    @Test
    @DisplayName("余额支付 happy path：扣余额、payment_record method=5 PAID、订单 3、桌台 4、PAY 流水、日志与推送")
    void memberBalanceSettleHappyPath() throws Exception {
        long memberId = seedMember(storeA, "13800010001", "会员甲", "100.00", 1);
        long tableId = seedTable("M24A01", 3);
        long orderId = seedOrder(tableId, 2, "20.00", List.of(line("10.00", 2, 2)));
        String orderNo = orderNo(orderId);

        JsonNode data = okSettle(orderId, Map.of("method", 5, "memberId", memberId), cashierToken);
        assertThat(data.get("order").get("status").asInt()).isEqualTo(3);
        assertThat(data.get("order").get("statusLabel").asText()).isEqualTo("已结账");
        assertThat(data.get("order").get("settledAt").isNull()).isFalse();
        JsonNode payment = data.get("payment");
        assertThat(payment.get("status").asInt()).isEqualTo(1);
        assertThat(payment.get("method").asInt()).isEqualTo(5);
        assertThat(payment.get("methodLabel").asText()).isEqualTo("会员储值");
        assertThat(payment.get("amount").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(payment.get("paidAt").isNull()).isFalse();
        assertThat(payment.path("mockContent").isMissingNode() || payment.path("mockContent").isNull()).isTrue();
        assertThat(data.get("tableStatus").asInt()).isEqualTo(4);
        assertThat(tableStatus(tableId)).isEqualTo(4);

        Map<String, Object> member = memberRow(memberId);
        assertThat((BigDecimal) member.get("balance")).isEqualByComparingTo("80.00");
        assertThat((BigDecimal) member.get("total_pay")).isEqualByComparingTo("20.00");
        assertThat((BigDecimal) member.get("total_recharge")).isEqualByComparingTo("0.00");
        assertThat(count("SELECT COUNT(*) FROM payment_record WHERE order_id = ? AND method = 5 AND status = 1",
                orderId)).isEqualTo(1);

        List<Map<String, Object>> txs = memberTxs(memberId);
        assertThat(txs).hasSize(1);
        Map<String, Object> tx = txs.get(0);
        assertThat(((Number) tx.get("type")).intValue()).isEqualTo(2);
        assertThat((BigDecimal) tx.get("amount")).isEqualByComparingTo("20.00");
        assertThat((BigDecimal) tx.get("balance_after")).isEqualByComparingTo("80.00");
        assertThat(((Number) tx.get("order_id")).longValue()).isEqualTo(orderId);
        assertThat(tx.get("order_no")).isEqualTo(orderNo);
        assertThat(tx.get("refund_no")).isEqualTo("");
        assertThat(tx.get("operator_name")).isEqualTo(cashierName);

        Map<String, Object> payLog = latestOrderLog(orderId, "支付成功");
        assertThat(String.valueOf(payLog.get("detail")))
                .contains("方式=会员储值", "方式类型=即时", "余额=80.00", "会员=会员甲/13800010001");
        Map<String, Object> memberLog = latestMemberLog(memberId, "会员储值支付");
        assertThat(memberLog).isNotNull();
        assertThat(String.valueOf(memberLog.get("detail"))).contains(orderNo, "金额=20.00", "余额=80.00");

        verify(pushService, times(1)).pushOrderStatusAfterCommit(storeA, orderNo, 2, 3);
        verify(pushService, times(1)).pushTableStatusAfterCommit(storeA, tableId, 4);
    }

    @Test
    @DisplayName("余额支付按优惠后的应收实付扣款：40 元 85 折 → 应收 34，余额 100→66，PAY 流水 34")
    void memberBalanceSettleUsesPayAfterDiscount() throws Exception {
        long memberId = seedMember(storeA, "13800010002", "会员乙", "100.00", 1);
        long tableId = seedTable("M24A02", 3);
        long orderId = seedOrder(tableId, 2, "40.00", List.of(line("40.00", 1, 2)));

        JsonNode data = okSettle(orderId, Map.of("method", 5, "memberId", memberId, "discountRate", new BigDecimal("0.85")),
                managerToken);
        assertThat(data.get("order").get("discountAmount").decimalValue()).isEqualByComparingTo("6.00");
        assertThat(data.get("order").get("payAmount").decimalValue()).isEqualByComparingTo("34.00");
        assertThat(data.get("payment").get("amount").decimalValue()).isEqualByComparingTo("34.00");
        assertThat(balanceOf(memberId)).isEqualByComparingTo("66.00");
        Map<String, Object> member = memberRow(memberId);
        assertThat((BigDecimal) member.get("total_pay")).isEqualByComparingTo("34.00");
        List<Map<String, Object>> txs = memberTxs(memberId);
        assertThat(txs).hasSize(1);
        assertThat((BigDecimal) txs.get(0).get("amount")).isEqualByComparingTo("34.00");
        assertThat((BigDecimal) txs.get(0).get("balance_after")).isEqualByComparingTo("66.00");
    }

    @Test
    @DisplayName("余额不足 4001「会员余额不足」且无脏数据：整笔事务回滚（订单未结、桌台回滚、无支付单/流水/日志、余额不变）")
    void insufficientBalanceRollsBackEverything() throws Exception {
        long memberId = seedMember(storeA, "13800010003", "会员丙", "10.00", 1);
        // 桌台 2 已下单：结算会先自动补做发起结账（2→3），随后余额不足 4001 应把桌台与日志一并回滚
        long tableId = seedTable("M24B01", 2);
        long orderId = seedOrder(tableId, 2, "20.00", List.of(line("10.00", 2, 2)));

        var response = settle(orderId, Map.of("method", 5, "memberId", memberId), cashierToken, null, null);
        assertThat(response.getStatus()).isEqualTo(400);
        JsonNode body = body(response);
        assertThat(body.get("code").asInt()).isEqualTo(4001);
        assertThat(body.get("message").asText()).isEqualTo("会员余额不足");

        assertThat(balanceOf(memberId)).isEqualByComparingTo("10.00");
        assertThat((BigDecimal) memberRow(memberId).get("total_pay")).isEqualByComparingTo("0.00");
        assertThat(memberTxs(memberId)).isEmpty();
        assertThat(count("SELECT COUNT(*) FROM payment_record WHERE order_id = ?", orderId)).isZero();
        assertThat(orderStatus(orderId)).isEqualTo(2);
        assertThat(tableStatus(tableId)).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM operation_log WHERE store_id = ? AND object_id = ? "
                + "AND action IN ('发起结账','支付成功')", storeA, orderId)).isZero();
        assertThat(count("SELECT COUNT(*) FROM operation_log WHERE store_id = ? AND object_type = 'member' "
                + "AND object_id = ?", storeA, memberId)).isZero();
    }

    @Test
    @DisplayName("会员不可用：缺 memberId / 不存在 / 停用 / 他店均 4001；method≠5 忽略 memberId 不扣余额；非法方式提示含 5")
    void memberUnavailableAndNonMemberMethodIgnored() throws Exception {
        long validMember = seedMember(storeA, "13800010004", "会员丁", "100.00", 1);
        long disabledMember = seedMember(storeA, "13800010005", "停用会员", "100.00", 0);
        long otherStoreMember = seedMember(storeB, "13800010006", "他店会员", "100.00", 1);
        long tableId = seedTable("M24C01", 3);
        long orderId = seedOrder(tableId, 2, "20.00", List.of(line("10.00", 2, 2)));

        assertCode(settle(orderId, Map.of("method", 5), cashierToken, null, null), 4001, "请选择会员");
        assertCode(settle(orderId, Map.of("method", 5, "memberId", 999999999L), cashierToken, null, null), 4001,
                "会员不存在或已停用");
        assertCode(settle(orderId, Map.of("method", 5, "memberId", disabledMember), cashierToken, null, null), 4001,
                "会员不存在或已停用");
        assertCode(settle(orderId, Map.of("method", 5, "memberId", otherStoreMember), cashierToken, null, null), 4001,
                "会员不存在或已停用");
        var invalidMethod = settle(orderId, Map.of("method", 9), cashierToken, null, null);
        assertThat(invalidMethod.getStatus()).isEqualTo(400);
        assertThat(body(invalidMethod).get("code").asInt()).isEqualTo(4001);
        assertThat(body(invalidMethod).get("message").asText()).contains("5 会员储值");

        // 失败尝试均不留痕迹
        assertThat(balanceOf(validMember)).isEqualByComparingTo("100.00");
        assertThat(balanceOf(disabledMember)).isEqualByComparingTo("100.00");
        assertThat(balanceOf(otherStoreMember)).isEqualByComparingTo("100.00");
        assertThat(memberTxs(validMember)).isEmpty();
        assertThat(memberTxs(disabledMember)).isEmpty();
        assertThat(memberTxs(otherStoreMember)).isEmpty();
        assertThat(count("SELECT COUNT(*) FROM payment_record WHERE order_id = ?", orderId)).isZero();
        assertThat(orderStatus(orderId)).isEqualTo(2);
        assertThat(tableStatus(tableId)).isEqualTo(3);

        // 现金结算带 memberId：非 5 方式忽略 memberId，不扣余额、不写会员流水
        JsonNode cash = okSettle(orderId, Map.of("method", 3, "memberId", validMember), cashierToken);
        assertThat(cash.get("payment").get("method").asInt()).isEqualTo(3);
        assertThat(cash.get("payment").get("status").asInt()).isEqualTo(1);
        assertThat(balanceOf(validMember)).isEqualByComparingTo("100.00");
        assertThat(memberTxs(validMember)).isEmpty();
    }

    @Test
    @DisplayName("并发两单同一会员结算：条件更新兜底一成一败、余额非负（20 → 5）、只产生一条 PAY 流水")
    void concurrentSettleNeverOverdraws() throws Exception {
        long memberId = seedMember(storeA, "13800010007", "并发会员", "20.00", 1);
        long table1 = seedTable("M24D01", 3);
        long table2 = seedTable("M24D02", 3);
        long order1 = seedOrder(table1, 2, "15.00", List.of(line("15.00", 1, 2)));
        long order2 = seedOrder(table2, 2, "15.00", List.of(line("15.00", 1, 2)));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Long> orderIds = List.of(order1, order2);
            List<Future<MockHttpServletResponse>> futures = new ArrayList<>();
            for (Long orderId : orderIds) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await(5, TimeUnit.SECONDS);
                    return settle(orderId, Map.of("method", 5, "memberId", memberId), cashierToken, null, null);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            int success = 0;
            int rejected = 0;
            for (Future<MockHttpServletResponse> future : futures) {
                MockHttpServletResponse response = future.get(30, TimeUnit.SECONDS);
                if (response.getStatus() == 200) {
                    success++;
                } else {
                    assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(400);
                    assertThat(body(response).get("code").asInt()).isEqualTo(4001);
                    assertThat(body(response).get("message").asText()).contains("会员余额不足");
                    rejected++;
                }
            }
            assertThat(success).isEqualTo(1);
            assertThat(rejected).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }

        assertThat(balanceOf(memberId)).isEqualByComparingTo("5.00");
        assertThat((BigDecimal) memberRow(memberId).get("total_pay")).isEqualByComparingTo("15.00");
        List<Map<String, Object>> txs = memberTxs(memberId);
        assertThat(txs).hasSize(1);
        assertThat(((Number) txs.get(0).get("type")).intValue()).isEqualTo(2);
        assertThat((BigDecimal) txs.get(0).get("amount")).isEqualByComparingTo("15.00");
        assertThat((BigDecimal) txs.get(0).get("balance_after")).isEqualByComparingTo("5.00");
        Integer paid = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM payment_record WHERE store_id = ? AND method = 5 AND status = 1",
                Integer.class, storeA);
        assertThat(paid).isEqualTo(1);
        List<Integer> orderStatuses = List.of(orderStatus(order1), orderStatus(order2));
        assertThat(orderStatuses).containsExactlyInAnyOrder(3, 2);
        List<Integer> tableStatuses = List.of(tableStatus(table1), tableStatus(table2));
        assertThat(tableStatuses).containsExactlyInAnyOrder(4, 3);
    }

    // ------------------------------------------------------------------ 退款回补

    @Test
    @DisplayName("单品退款直接执行：库存回补后余额回补（60→70）与 total_pay 回退（40→30），写 REFUND 流水与日志")
    void refundItemDirectRestoresBalance() throws Exception {
        long memberId = seedMember(storeA, "13800010008", "退款会员甲", "100.00", 1);
        long skuId = seedSku("标准", "10.00", 10);
        seedRedisStock(skuId, "8");
        long tableId = seedTable("M24E01", 3);
        long orderId = seedOrder(tableId, 2, "40.00", List.of(line("10.00", 1, 2), line("30.00", 1, 2)));
        long item1 = firstItemId(orderId);
        long item2 = secondItemId(orderId);
        jdbcTemplate.update("UPDATE order_item SET sku_id = ? WHERE id = ?", skuId, item1);
        String orderNo = orderNo(orderId);

        okSettle(orderId, Map.of("method", 5, "memberId", memberId), cashierToken);
        assertThat(balanceOf(memberId)).isEqualByComparingTo("60.00");
        assertThat((BigDecimal) memberRow(memberId).get("total_pay")).isEqualByComparingTo("40.00");

        JsonNode refund = okRefund(orderId, 2, List.of(item1), "菜做错了", cashierToken);
        assertThat(refund.get("auditStatus").asInt()).isEqualTo(1);
        assertThat(refund.get("amount").decimalValue()).isEqualByComparingTo("10.00");
        String refundNo = refund.get("refundNo").asText();

        assertThat(balanceOf(memberId)).isEqualByComparingTo("70.00");
        assertThat((BigDecimal) memberRow(memberId).get("total_pay")).isEqualByComparingTo("30.00");
        List<Map<String, Object>> txs = memberTxs(memberId);
        assertThat(txs).hasSize(2);
        Map<String, Object> tx = txs.get(1);
        assertThat(((Number) tx.get("type")).intValue()).isEqualTo(3);
        assertThat((BigDecimal) tx.get("amount")).isEqualByComparingTo("10.00");
        assertThat((BigDecimal) tx.get("balance_after")).isEqualByComparingTo("70.00");
        assertThat(((Number) tx.get("order_id")).longValue()).isEqualTo(orderId);
        assertThat(tx.get("order_no")).isEqualTo(orderNo);
        assertThat(tx.get("refund_no")).isEqualTo(refundNo);
        assertThat(tx.get("operator_name")).isEqualTo(cashierName);
        assertThat(latestMemberLog(memberId, "会员退款回补")).isNotNull();

        assertThat(orderStatus(orderId)).isEqualTo(3);
        assertThat(itemStatus(item1)).isEqualTo(3);
        assertThat(itemStatus(item2)).isEqualTo(2);
        assertThat(dbStock(skuId)).isEqualTo(11);
        assertThat(count("SELECT COUNT(*) FROM payment_record WHERE order_id = ?", orderId)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM payment_record WHERE order_id = ? AND method = 5 AND status = 1 "
                + "AND amount = 40.00", orderId)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM refund_record WHERE order_id = ? AND audit_status = 1 "
                + "AND amount = 10.00", orderId)).isEqualTo(1);
    }

    @Test
    @DisplayName("整单退款审核通过：申请时不动余额；审核通过后余额回补（40→100）、total_pay 归 0、REFUND 流水含 refundNo")
    void refundWholeApprovedRestoresBalance() throws Exception {
        long memberId = seedMember(storeA, "13800010009", "退款会员乙", "100.00", 1);
        long skuId = seedSku("标准", "30.00", 10);
        seedRedisStock(skuId, "8");
        long tableId = seedTable("M24E02", 3);
        long orderId = seedOrder(tableId, 2, "60.00", List.of(line("30.00", 2, 2)));
        long itemId = firstItemId(orderId);
        jdbcTemplate.update("UPDATE order_item SET sku_id = ? WHERE id = ?", skuId, itemId);
        String orderNo = orderNo(orderId);

        okSettle(orderId, Map.of("method", 5, "memberId", memberId), cashierToken);
        assertThat(balanceOf(memberId)).isEqualByComparingTo("40.00");

        JsonNode applied = okRefund(orderId, 1, null, "整单退", cashierToken);
        assertThat(applied.get("auditStatus").asInt()).isZero();
        assertThat(applied.get("amount").decimalValue()).isEqualByComparingTo("60.00");
        // 待审核阶段不动余额、不写 REFUND 流水
        assertThat(balanceOf(memberId)).isEqualByComparingTo("40.00");
        assertThat((BigDecimal) memberRow(memberId).get("total_pay")).isEqualByComparingTo("60.00");
        assertThat(memberTxs(memberId)).hasSize(1);

        long refundId = applied.get("id").asLong();
        JsonNode approved = okApprove(refundId, managerToken);
        assertThat(approved.get("auditStatus").asInt()).isEqualTo(1);
        String refundNo = approved.get("refundNo").asText();

        assertThat(balanceOf(memberId)).isEqualByComparingTo("100.00");
        assertThat((BigDecimal) memberRow(memberId).get("total_pay")).isEqualByComparingTo("0.00");
        List<Map<String, Object>> txs = memberTxs(memberId);
        assertThat(txs).hasSize(2);
        Map<String, Object> tx = txs.get(1);
        assertThat(((Number) tx.get("type")).intValue()).isEqualTo(3);
        assertThat((BigDecimal) tx.get("amount")).isEqualByComparingTo("60.00");
        assertThat((BigDecimal) tx.get("balance_after")).isEqualByComparingTo("100.00");
        assertThat(tx.get("order_no")).isEqualTo(orderNo);
        assertThat(tx.get("refund_no")).isEqualTo(refundNo);
        assertThat(tx.get("operator_name")).isEqualTo("I24 储值店长");
        assertThat(latestMemberLog(memberId, "会员退款回补")).isNotNull();

        assertThat(orderStatus(orderId)).isEqualTo(5);
        assertThat(itemStatus(itemId)).isEqualTo(3);
        assertThat(dbStock(skuId)).isEqualTo(12);
    }

    @Test
    @DisplayName("非储值单（现金）退款不回补会员：余额与流水不变")
    void nonMemberRefundLeavesMemberUntouched() throws Exception {
        long memberId = seedMember(storeA, "13800010010", "旁观会员", "100.00", 1);
        long skuId = seedSku("标准", "10.00", 10);
        seedRedisStock(skuId, "8");
        long tableId = seedTable("M24E03", 3);
        long orderId = seedOrder(tableId, 2, "100.00", List.of(line("10.00", 1, 2), line("90.00", 1, 2)));
        long item1 = firstItemId(orderId);
        jdbcTemplate.update("UPDATE order_item SET sku_id = ? WHERE id = ?", skuId, item1);

        okSettle(orderId, Map.of("method", 3, "memberId", memberId), cashierToken);
        assertThat(balanceOf(memberId)).isEqualByComparingTo("100.00");

        JsonNode refund = okRefund(orderId, 2, List.of(item1), "菜做错了", cashierToken);
        assertThat(refund.get("auditStatus").asInt()).isEqualTo(1);
        assertThat(refund.get("amount").decimalValue()).isEqualByComparingTo("10.00");

        assertThat(balanceOf(memberId)).isEqualByComparingTo("100.00");
        assertThat((BigDecimal) memberRow(memberId).get("total_pay")).isEqualByComparingTo("0.00");
        assertThat(memberTxs(memberId)).isEmpty();
        assertThat(count("SELECT COUNT(*) FROM operation_log WHERE store_id = ? AND object_type = 'member' "
                + "AND object_id = ?", storeA, memberId)).isZero();
        assertThat(itemStatus(item1)).isEqualTo(3);
        assertThat(orderStatus(orderId)).isEqualTo(3);
    }

    @Test
    @DisplayName("会员储值单查不到 PAY 流水：退款按数据异常 5000 回滚（退款单/明细/库存/订单均不变）")
    void memberOrderMissingPayTransactionRollsBackRefund() throws Exception {
        long memberId = seedMember(storeA, "13800010011", "异常会员", "100.00", 1);
        long skuId = seedSku("标准", "50.00", 10);
        seedRedisStock(skuId, "8");
        long tableId = seedTable("M24E04", 3);
        long orderId = seedOrder(tableId, 3, "50.00", List.of(line("50.00", 1, 2)));
        long itemId = firstItemId(orderId);
        jdbcTemplate.update("UPDATE order_item SET sku_id = ? WHERE id = ?", skuId, itemId);
        jdbcTemplate.update("UPDATE biz_order SET settled_at = NOW() WHERE id = ?", orderId);
        // 已支付记录是 method=5，但故意不写 member_transaction(PAY) → 数据异常
        seedPayment(orderId, 5, 1, "50.00");

        var response = refund(orderId, 1, null, "整单退", managerToken);
        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(500);
        assertThat(body(response).get("code").asInt()).isEqualTo(5000);
        assertThat(body(response).get("message").asText()).contains("未找到该订单的会员储值支付流水");

        assertThat(count("SELECT COUNT(*) FROM refund_record WHERE order_id = ?", orderId)).isZero();
        assertThat(count("SELECT COUNT(*) FROM refund_item WHERE store_id = ?", storeA)).isZero();
        assertThat(orderStatus(orderId)).isEqualTo(3);
        assertThat(itemStatus(itemId)).isEqualTo(2);
        assertThat(dbStock(skuId)).isEqualTo(10);
        assertThat(balanceOf(memberId)).isEqualByComparingTo("100.00");
        assertThat(memberTxs(memberId)).isEmpty();
    }

    // ------------------------------------------------------------------ 交班与报表

    @Test
    @DisplayName("交班：会员储值（method=5）不计现金/线上但计入订单量；methods 含「会员储值」行；matched 仍 true")
    void shiftExcludesMemberBalanceFromCashAndOnlineButCountsOrder() throws Exception {
        JsonNode opened = okData(submitJson("/api/pos/shift/open", cashierToken, null, null, null), "开班");
        assertThat(opened.get("status").asInt()).isZero();

        long memberId = seedMember(storeA, "13800010012", "交班会员", "100.00", 1);
        long table1 = seedTable("M24F01", 3);
        long order1 = seedOrder(table1, 2, "20.00", List.of(line("10.00", 2, 2)));
        okSettle(order1, Map.of("method", 5, "memberId", memberId), cashierToken);
        long table2 = seedTable("M24F02", 3);
        long order2 = seedOrder(table2, 2, "30.00", List.of(line("15.00", 2, 2)));
        okSettle(order2, Map.of("method", 3), cashierToken);
        // 结算写入的 paid_at 带纳秒，落 DATETIME(0) 可能进位到下一刻；交班窗口按秒截断，稍等让 end > paid_at
        Thread.sleep(1200);

        JsonNode report = okData(submitJson("/api/pos/shift/close", cashierToken, null, null, null), "交班");
        JsonNode shift = report.get("shift");
        assertThat(shift.get("status").asInt()).isEqualTo(1);
        assertThat(shift.get("cashAmount").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(shift.get("onlineAmount").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(shift.get("refundAmount").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(shift.get("discountAmount").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(shift.get("orderCount").asInt()).isEqualTo(2);

        JsonNode check = report.get("check");
        assertThat(check.get("matched").asBoolean()).isTrue();
        assertThat(check.get("realtimeCashAmount").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(check.get("realtimeOnlineAmount").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(check.get("realtimeOrderCount").asInt()).isEqualTo(2);

        JsonNode methods = report.get("methods");
        assertThat(methods).hasSize(5);
        JsonNode memberRow = null;
        JsonNode cashRow = null;
        for (JsonNode row : methods) {
            if (row.get("method").asInt() == 5) {
                memberRow = row;
            } else if (row.get("method").asInt() == 3) {
                cashRow = row;
            }
        }
        assertThat(memberRow).as("methods[] 应含 method=5 行").isNotNull();
        assertThat(memberRow.get("methodLabel").asText()).isEqualTo("会员储值");
        assertThat(memberRow.get("amount").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(memberRow.get("count").asInt()).isEqualTo(1);
        assertThat(cashRow).isNotNull();
        assertThat(cashRow.get("amount").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(cashRow.get("count").asInt()).isEqualTo(1);

        assertThat(balanceOf(memberId)).isEqualByComparingTo("80.00");
    }

    @Test
    @DisplayName("报表：营业额按订单 pay_amount，含会员储值支付订单（储值 20 + 现金 30 → 毛额/净额 50、订单量 2）")
    void reportIncludesMemberBalanceOrderAmount() throws Exception {
        long memberId = seedMember(storeA, "13800010013", "报表会员", "100.00", 1);
        long table1 = seedTable("M24G01", 3);
        long order1 = seedOrder(table1, 2, "20.00", List.of(line("10.00", 2, 2)));
        okSettle(order1, Map.of("method", 5, "memberId", memberId), cashierToken);
        long table2 = seedTable("M24G02", 3);
        long order2 = seedOrder(table2, 2, "30.00", List.of(line("15.00", 2, 2)));
        okSettle(order2, Map.of("method", 3), cashierToken);

        String today = LocalDate.now().format(DateTimeFormatter.ISO_DATE);
        MockHttpServletRequestBuilder request = get("/api/admin/report/summary")
                .header("Authorization", "Bearer " + managerToken)
                .param("dateFrom", today)
                .param("dateTo", today);
        JsonNode data = okData(mockMvc.perform(request).andReturn().getResponse(), "报表");
        JsonNode kpi = data.get("kpi");
        assertThat(kpi.get("grossRevenue").decimalValue()).isEqualByComparingTo("50.00");
        assertThat(kpi.get("netRevenue").decimalValue()).isEqualByComparingTo("50.00");
        assertThat(kpi.get("refundAmount").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(kpi.get("orderCount").asLong()).isEqualTo(2);
    }

    // ------------------------------------------------------------------ 权限

    @Test
    @DisplayName("权限与门店：结算无令牌 401、总部 403、带 storeId 参数/头 4001")
    void settlePermissionsAndStoreScope() throws Exception {
        long memberId = seedMember(storeA, "13800010014", "权限会员", "100.00", 1);
        long tableId = seedTable("M24H01", 3);
        long orderId = seedOrder(tableId, 2, "20.00", List.of(line("10.00", 2, 2)));
        Map<String, Object> payload = Map.of("method", 5, "memberId", memberId);

        var anonymous = mockMvc.perform(post("/api/pos/order/" + orderId + "/settle")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andReturn().getResponse();
        assertThat(anonymous.getStatus()).isEqualTo(401);

        var hq = settle(orderId, payload, hqToken, null, null);
        assertThat(hq.getStatus()).isEqualTo(403);

        var param = settle(orderId, payload, cashierToken, null, String.valueOf(storeA));
        assertThat(param.getStatus()).isEqualTo(400);
        assertThat(body(param).get("code").asInt()).isEqualTo(4001);
        var header = settle(orderId, payload, cashierToken, storeA, null);
        assertThat(header.getStatus()).isEqualTo(400);
        assertThat(body(header).get("code").asInt()).isEqualTo(4001);

        // 失败均未扣款
        assertThat(balanceOf(memberId)).isEqualByComparingTo("100.00");
        assertThat(memberTxs(memberId)).isEmpty();
        assertThat(orderStatus(orderId)).isEqualTo(2);
    }

    // ------------------------------------------------------------------ 辅助

    private Map<String, Object> line(String price, int quantity, int status) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("price", new BigDecimal(price));
        line.put("quantity", quantity);
        line.put("status", status);
        return line;
    }

    private long seedMember(long ownerStore, String phone, String name, String balance, int status) {
        jdbcTemplate.update("DELETE FROM member_transaction WHERE store_id = ? AND member_id IN "
                + "(SELECT id FROM member WHERE store_id = ? AND phone = ?)", ownerStore, ownerStore, phone);
        jdbcTemplate.update("DELETE FROM member WHERE store_id = ? AND phone = ?", ownerStore, phone);
        jdbcTemplate.update("INSERT INTO member (store_id, phone, name, balance, total_recharge, total_pay, "
                        + "status, deleted) VALUES (?, ?, ?, ?, 0.00, 0.00, ?, 0)",
                ownerStore, phone, name, new BigDecimal(balance), status);
        return jdbcTemplate.queryForObject("SELECT id FROM member WHERE store_id = ? AND phone = ?",
                Long.class, ownerStore, phone);
    }

    private Map<String, Object> memberRow(long memberId) {
        return jdbcTemplate.queryForMap("SELECT * FROM member WHERE id = ?", memberId);
    }

    private BigDecimal balanceOf(long memberId) {
        return jdbcTemplate.queryForObject("SELECT balance FROM member WHERE id = ?", BigDecimal.class, memberId);
    }

    private List<Map<String, Object>> memberTxs(long memberId) {
        return jdbcTemplate.queryForList("SELECT * FROM member_transaction WHERE member_id = ? ORDER BY id",
                memberId);
    }

    private Map<String, Object> latestMemberLog(long memberId, String action) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM operation_log WHERE store_id = ? AND object_type = 'member' AND object_id = ? "
                        + "AND action = ? ORDER BY id DESC LIMIT 1", storeA, memberId, action);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Map<String, Object> latestOrderLog(long orderId, String action) {
        return jdbcTemplate.queryForMap("SELECT * FROM operation_log WHERE store_id = ? AND object_type = 'biz_order' "
                + "AND object_id = ? AND action = ? ORDER BY id DESC LIMIT 1", storeA, orderId, action);
    }

    private long seedStore(String code, String name) {
        jdbcTemplate.update("DELETE FROM store WHERE store_code = ?", code);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, "
                + "deleted) VALUES (?, ?, '', '', 1, 0, 0)", code, name);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, code);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        createdStores.add(id);
        return id;
    }

    private long seedTable(String tableNo, int status) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ? AND table_no = ?", storeA, tableNo);
        jdbcTemplate.update("INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) "
                + "VALUES (?, ?, 'I-24 储值区', ?, 4, 0)", storeA, tableNo, status);
        return jdbcTemplate.queryForObject("SELECT id FROM dining_table WHERE store_id = ? AND table_no = ? "
                + "AND deleted = 0", Long.class, storeA, tableNo);
    }

    private long seedSku(String skuName, String priceExtra, int stock) {
        String dishName = "I24菜" + SEQ.incrementAndGet();
        jdbcTemplate.update("INSERT INTO dish (store_id, category_id, dish_name, image_url, price, unit, description, "
                + "status, sort_no, deleted) VALUES (?, 0, ?, '', 10.00, '份', '', 1, 0, 0)", storeA, dishName);
        Long dishId = jdbcTemplate.queryForObject(
                "SELECT id FROM dish WHERE store_id = ? ORDER BY id DESC LIMIT 1", Long.class, storeA);
        jdbcTemplate.update("INSERT INTO dish_sku (store_id, dish_id, sku_name, price_extra, stock, status, sort_no, "
                + "deleted) VALUES (?, ?, ?, ?, ?, 1, 0, 0)", storeA, dishId, skuName,
                new BigDecimal(priceExtra), stock);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM dish_sku WHERE store_id = ? ORDER BY id DESC LIMIT 1", Long.class, storeA);
    }

    private void seedRedisStock(long skuId, String value) {
        String key = "catering:stock:" + storeA + ":" + skuId;
        redis.opsForValue().set(key, value);
        createdStockKeys.add(key);
    }

    private long seedOrder(long tableId, int nextStatus, String payAmount, List<Map<String, Object>> lines) {
        String orderNo = storeCode + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        String tableNo = jdbcTemplate.queryForObject("SELECT table_no FROM dining_table WHERE id = ?",
                String.class, tableId);
        jdbcTemplate.update("INSERT INTO biz_order (order_no, store_id, table_id, table_no, source, status, "
                        + "guest_count, total_amount, discount_amount, pay_amount, remark, idempotent_key, "
                        + "created_at, updated_at, deleted) VALUES (?, ?, ?, ?, 2, ?, 1, ?, 0.00, ?, '', ?, NOW(), NOW(), 0)",
                orderNo, storeA, tableId, tableNo, nextStatus, payAmount, payAmount, "p24-" + orderNo);
        Long orderId = jdbcTemplate.queryForObject("SELECT id FROM biz_order WHERE order_no = ?",
                Long.class, orderNo);
        for (Map<String, Object> line : lines) {
            BigDecimal price = (BigDecimal) line.get("price");
            int quantity = (Integer) line.get("quantity");
            int status = (Integer) line.get("status");
            BigDecimal amount = price.multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.HALF_UP);
            jdbcTemplate.update("INSERT INTO order_item (store_id, order_id, order_no, dish_id, dish_name, sku_id, "
                            + "sku_name, price, quantity, amount, remark, status, created_at, updated_at, deleted) "
                            + "VALUES (?, ?, ?, 0, '测试菜', 0, '', ?, ?, ?, '', ?, NOW(), NOW(), 0)",
                    storeA, orderId, orderNo, price, quantity, amount, status);
        }
        return orderId;
    }

    private void seedPayment(long orderId, int method, int status, String amount) {
        String payNo = "P24" + System.nanoTime() + SEQ.incrementAndGet();
        String orderNo = orderNo(orderId);
        jdbcTemplate.update("INSERT INTO payment_record (pay_no, store_id, order_id, order_no, method, amount, "
                        + "status, operator_id, paid_at, created_at, updated_at, deleted) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), NOW(), 0)",
                payNo, storeA, orderId, orderNo, method, new BigDecimal(amount), status, cashierId,
                status == 1 ? java.sql.Timestamp.valueOf(LocalDateTime.now().withNano(0)) : null);
    }

    private long firstItemId(long orderId) {
        return jdbcTemplate.queryForObject("SELECT id FROM order_item WHERE order_id = ? ORDER BY id LIMIT 1",
                Long.class, orderId);
    }

    private long secondItemId(long orderId) {
        return jdbcTemplate.queryForObject("SELECT id FROM order_item WHERE order_id = ? ORDER BY id LIMIT 1 OFFSET 1",
                Long.class, orderId);
    }

    private int orderStatus(long orderId) {
        return jdbcTemplate.queryForObject("SELECT status FROM biz_order WHERE id = ?", Integer.class, orderId);
    }

    private String orderNo(long orderId) {
        return jdbcTemplate.queryForObject("SELECT order_no FROM biz_order WHERE id = ?", String.class, orderId);
    }

    private int tableStatus(long tableId) {
        return jdbcTemplate.queryForObject("SELECT status FROM dining_table WHERE id = ?", Integer.class, tableId);
    }

    private int itemStatus(long itemId) {
        return jdbcTemplate.queryForObject("SELECT status FROM order_item WHERE id = ?", Integer.class, itemId);
    }

    private int dbStock(long skuId) {
        return jdbcTemplate.queryForObject("SELECT stock FROM dish_sku WHERE id = ?", Integer.class, skuId);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private JsonNode okSettle(long orderId, Map<String, Object> payload, String token) throws Exception {
        return okData(settle(orderId, payload, token, null, null), "结算");
    }

    private MockHttpServletResponse settle(long orderId, Map<String, Object> payload, String token,
                                           Long headerStore, String paramStore) throws Exception {
        return submitJson("/api/pos/order/" + orderId + "/settle", token,
                objectMapper.writeValueAsString(payload), headerStore, paramStore);
    }

    private JsonNode okRefund(long orderId, int type, List<Long> items, String reason, String token)
            throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderId", orderId);
        payload.put("refundType", type);
        if (items != null) {
            payload.put("itemIds", items);
        }
        payload.put("reason", reason);
        return okData(submitJson("/api/pos/order/refund", token, objectMapper.writeValueAsString(payload),
                null, null), "退款申请");
    }

    private MockHttpServletResponse refund(long orderId, int type, List<Long> items, String reason, String token)
            throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderId", orderId);
        payload.put("refundType", type);
        if (items != null) {
            payload.put("itemIds", items);
        }
        payload.put("reason", reason);
        return submitJson("/api/pos/order/refund", token, objectMapper.writeValueAsString(payload), null, null);
    }

    private JsonNode okApprove(long refundId, String token) throws Exception {
        return okData(submitJson("/api/pos/refund/" + refundId + "/approve", token, null, null, null), "审核通过");
    }

    private MockHttpServletResponse submitJson(String path, String token, String payload, Long headerStore,
                                               String paramStore) throws Exception {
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

    private JsonNode okData(MockHttpServletResponse response, String action) throws Exception {
        JsonNode body = body(response);
        assertThat(response.getStatus()).as(action + "应成功: " + body).isEqualTo(200);
        assertThat(body.get("code").asInt()).as(body.toString()).isZero();
        return body.get("data");
    }

    private void assertCode(MockHttpServletResponse response, int code, String messageFragment) throws Exception {
        JsonNode body = body(response);
        assertThat(response.getStatus()).as(body.toString()).isEqualTo(400);
        assertThat(body.get("code").asInt()).as(body.toString()).isEqualTo(code);
        assertThat(body.get("message").asText()).contains(messageFragment);
    }

    private JsonNode body(MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private Credential tokenFor(long ownerStore, String role, String templateUsername, String password,
                                String realName) throws Exception {
        String username = "s24_" + role.toLowerCase() + "_" + (System.nanoTime() % 100000) + "_" + SEQ.incrementAndGet();
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                        + "status, deleted) SELECT ?, password, ?, '', ?, ?, 1, 0 FROM sys_user WHERE username = ?",
                username, realName, role, ownerStore, templateUsername);
        Long userId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        createdUsers.add(userId);
        return new Credential(userId, login(username, password));
    }

    private String hqToken() throws Exception {
        String username = "s24_hq_" + (System.nanoTime() % 100000) + "_" + SEQ.incrementAndGet();
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                        + "status, deleted) SELECT ?, password, 'I24 总部', '', 'HQ_ADMIN', 0, 1, 0 "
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

    private record Credential(long id, String token) {
    }
}
