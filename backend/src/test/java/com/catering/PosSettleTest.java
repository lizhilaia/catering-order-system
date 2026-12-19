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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * POS 结账与结算契约测试（I-12）。
 *
 * <h3>锁住的语义</h3>
 * <ul>
 *   <li>发起结账：桌台必须 2、该桌所有未结账订单必须都是 2；否则 4002；成功 2→3 并推 TABLE_STATUS(3)；</li>
 *   <li>结算：订单必须 2（否则 4004）；桌台 2 已下单时在同一事务内自动补做发起结账（2→3，未全部出餐 4002「未出餐」），桌台 3 直接结算，其他状态 4002；现金/银行卡即时完成，微信/支付宝只落待支付单；</li>
 *   <li>金额：total/discount/pay/payment.amount 同源；赠送 + 折扣 + 抹零组合满足 total − discount = pay；</li>
 *   <li>优惠权限：收银员赠送 403；折扣超上限 403（10% / 30% 可断言）；</li>
 *   <li>一单一条已支付记录；二次结算 4004；现金结算后旧模拟单可被 mock-success 幂等关闭（200）；</li>
 *   <li>末单支付成功才 3→4；多单桌未结清前保持 3；</li>
 *   <li>0 元订单不能结算（退成空单在改单侧已拒绝，这里是第二道闸）；</li>
 *   <li>权限与门店：401 / 总部 403 / storeId 参数或头 4001 / 总部+storeId → 4001。</li>
 * </ul>
 *
 * <p>只写测试库 {@code catering_order_test_iso}，每个用例自建门店/账号/桌台/订单，{@link #cleanUp()} 精确清理。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PosSettleTest {

    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
    private static final AtomicInteger SEQ = new AtomicInteger();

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
    private String cashierToken;
    private String cashierName;
    private String managerToken;
    private final List<Long> createdStores = new ArrayList<>();
    private final List<Long> createdUsers = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        storeCode = "S12S" + (System.nanoTime() % 100_000);
        storeId = seedStore(storeCode);
        Credential cashier = tokenFor("CASHIER", "cashier01", "Cashier@123", "I12 收银员");
        cashierToken = cashier.token();
        cashierName = cashier.username();
        managerToken = tokenFor("MANAGER", "manager01", "Store@123", "I12 店长").token();
    }

    @AfterEach
    void cleanUp() {
        List<Long> stores = new ArrayList<>(createdStores);
        stores.add(storeId);
        for (Long id : stores) {
            jdbcTemplate.update("DELETE FROM payment_record WHERE store_id = ?", id);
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

    // ------------------------------------------------------------------ 发起结账

    @Test
    @DisplayName("发起结账：未出餐/空桌/非已下单桌均 4002；全部出餐后 2→3 并推 TABLE_STATUS(3)")
    void checkoutGuardsAndSuccess() throws Exception {
        long tableId = seedTable("S-A01", 2);
        long orderId = seedOrder(tableId, 1, "20.00", lines(line("10.00", 2, 1)));

        var notReady = checkout(tableId, cashierToken, null, null);
        assertThat(notReady.getStatus()).isEqualTo(400);
        assertThat(body(notReady).get("code").asInt()).isEqualTo(4002);
        assertThat(body(notReady).get("message").asText()).contains("未出餐", "不允许发起结账");

        jdbcTemplate.update("UPDATE biz_order SET status = 2 WHERE id = ?", orderId);
        JsonNode data = okCheckout(tableId);
        assertThat(data.get("tableStatus").asInt()).isEqualTo(3);
        assertThat(data.get("tableStatusLabel").asText()).isEqualTo("待结账");
        assertThat(data.get("unpaidTotal").decimalValue()).isEqualByComparingTo(new BigDecimal("20.00"));
        assertThat(tableStatus(tableId)).isEqualTo(3);
        assertThat(latestTableLog(tableId, "发起结账").get("object_type")).isEqualTo("dining_table");
        verify(pushService, times(1)).pushTableStatusAfterCommit(storeId, tableId, 3);

        long empty = seedTable("S-A02", 2);
        var noOrders = checkout(empty, cashierToken, null, null);
        assertThat(noOrders.getStatus()).isEqualTo(400);
        assertThat(body(noOrders).get("message").asText()).contains("没有未结账订单");

        long opened = seedTable("S-A03", 1);
        var wrongStatus = checkout(opened, cashierToken, null, null);
        assertThat(wrongStatus.getStatus()).isEqualTo(400);
        assertThat(body(wrongStatus).get("message").asText()).contains("「已开台」", "不允许发起结账");
    }

    // ------------------------------------------------------------------ 现金即时结算

    @Test
    @DisplayName("现金结算：订单 2→3、桌台 3→4、支付记录 status=1 且金额等于 pay_amount；推送与日志齐全")
    void cashSettleCompletesOrderAndTable() throws Exception {
        long tableId = seedTable("S-B01", 3);
        long orderId = seedOrder(tableId, 2, "20.00", lines(line("10.00", 2, 2)));
        String orderNo = orderNo(orderId);

        JsonNode data = okSettle(orderId, Map.of("method", 3));
        assertThat(data.get("order").get("status").asInt()).isEqualTo(3);
        assertThat(data.get("order").get("statusLabel").asText()).isEqualTo("已结账");
        assertThat(data.get("order").get("settledAt").isNull()).isFalse();
        assertThat(data.get("payment").get("status").asInt()).isEqualTo(1);
        assertThat(data.get("payment").get("amount").decimalValue())
                .isEqualByComparingTo(new BigDecimal("20.00"));
        assertThat(data.get("payment").get("paidAt").isNull()).isFalse();
        assertThat(data.get("tableStatus").asInt()).isEqualTo(4);
        assertThat(tableStatus(tableId)).isEqualTo(4);
        assertThat(paidRecords(orderId)).isEqualTo(1);
        assertThat(paymentAmount(orderId)).isEqualByComparingTo(new BigDecimal("20.00"));
        assertThat(payAmount(orderId)).isEqualByComparingTo(new BigDecimal("20.00"));

        Map<String, Object> log = latestLog(orderId, "支付成功");
        assertThat(log.get("username")).isEqualTo(cashierName);
        assertThat(String.valueOf(log.get("detail"))).contains("方式=现金", "应收=20.00");
        verify(pushService, times(1)).pushOrderStatusAfterCommit(storeId, orderNo, 2, 3);
        verify(pushService, times(1)).pushTableStatusAfterCommit(storeId, tableId, 4);
    }

    @Test
    @DisplayName("二次结算 4004，message 带「已结账」；已支付记录仍恰好 1 条")
    void secondSettleRejected() throws Exception {
        long tableId = seedTable("S-B02", 3);
        long orderId = seedOrder(tableId, 2, "20.00", lines(line("10.00", 2, 2)));
        okSettle(orderId, Map.of("method", 3));

        var second = settle(orderId, Map.of("method", 3), cashierToken, null, null);
        assertThat(second.getStatus()).isEqualTo(400);
        JsonNode body = body(second);
        assertThat(body.get("code").asInt()).isEqualTo(4004);
        assertThat(body.get("message").asText()).contains("「已结账」", "不允许结算");
        assertThat(body.get("data").isNull()).isTrue();
        assertThat(paidRecords(orderId)).isEqualTo(1);
        assertThat(tableStatus(tableId)).isEqualTo(4);
    }

    @Test
    @DisplayName("微信模拟支付：订单保持 2、桌台保持 3；演示成功后 3/1/4；重复触发幂等")
    void mockPaymentPendingThenSuccess() throws Exception {
        long tableId = seedTable("S-B03", 3);
        long orderId = seedOrder(tableId, 2, "20.00", lines(line("10.00", 2, 2)));

        JsonNode pending = okSettle(orderId, Map.of("method", 1));
        assertThat(pending.get("order").get("status").asInt()).isEqualTo(2);
        assertThat(pending.get("payment").get("status").asInt()).isEqualTo(0);
        assertThat(pending.get("payment").get("mockContent").asText())
                .startsWith("MOCKPAY:").doesNotContain("http");
        assertThat(pending.get("tableStatus").asInt()).isEqualTo(3);
        assertThat(orderStatus(orderId)).isEqualTo(2);
        assertThat(tableStatus(tableId)).isEqualTo(3);
        String payNo = pending.get("payment").get("payNo").asText();

        JsonNode paid = okMockSuccess(payNo);
        assertThat(paid.get("status").asInt()).isEqualTo(1);
        assertThat(orderStatus(orderId)).isEqualTo(3);
        assertThat(tableStatus(tableId)).isEqualTo(4);
        assertThat(paidRecords(orderId)).isEqualTo(1);

        JsonNode again = okMockSuccess(payNo);
        assertThat(again.get("status").asInt()).isEqualTo(1);
        assertThat(orderStatus(orderId)).isEqualTo(3);
        assertThat(paidRecords(orderId)).isEqualTo(1);
        assertThat(tableStatus(tableId)).isEqualTo(4);
    }

    @Test
    @DisplayName("现金结算后的残留模拟单：mock-success 幂等返回 200 并关闭旧单，不产生第二条已支付")
    void mockSuccessClosesResidualPendingWhenOrderSettled() throws Exception {
        long tableId = seedTable("S-B04", 3);
        long orderId = seedOrder(tableId, 2, "20.00", lines(line("10.00", 2, 2)));

        String payNo = okSettle(orderId, Map.of("method", 1))
                .get("payment").get("payNo").asText();
        assertThat(paymentStatus(payNo)).isZero();

        okSettle(orderId, Map.of("method", 3));
        assertThat(orderStatus(orderId)).isEqualTo(3);
        assertThat(paymentStatus(payNo)).isEqualTo(2);
        assertThat(paidRecords(orderId)).isEqualTo(1);

        JsonNode residual = okMockSuccess(payNo);
        assertThat(residual.get("status").asInt()).isEqualTo(2);
        assertThat(orderStatus(orderId)).isEqualTo(3);
        assertThat(paidRecords(orderId)).isEqualTo(1);
        assertThat(tableStatus(tableId)).isEqualTo(4);
    }

    // ------------------------------------------------------------------ 金额与优惠

    @Test
    @DisplayName("赠送 + 9 折 + 抹零组合：先剔赠送再打折再抹零，total − discount = pay = payment.amount")
    void discountComboGiftRateRoundOff() throws Exception {
        long tableId = seedTable("S-C01", 3);
        long orderId = seedOrder(tableId, 2, "100.00",
                lines(line("10.00", 1, 2), line("90.00", 1, 2)));
        long giftItemId = firstItemId(orderId);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("method", 3);
        payload.put("discountRate", new BigDecimal("0.9"));
        payload.put("giftItemIds", List.of(giftItemId));
        payload.put("roundOff", true);
        JsonNode data = okSettleAs(orderId, payload, managerToken);

        assertThat(data.get("order").get("totalAmount").decimalValue())
                .isEqualByComparingTo(new BigDecimal("100.00"));
        // 赠送 10 + 折扣 9 + 抹零 0 = 19；应付 81
        assertThat(data.get("order").get("discountAmount").decimalValue())
                .isEqualByComparingTo(new BigDecimal("19.00"));
        assertThat(data.get("order").get("payAmount").decimalValue())
                .isEqualByComparingTo(new BigDecimal("81.00"));
        assertThat(data.get("payment").get("amount").decimalValue())
                .isEqualByComparingTo(new BigDecimal("81.00"));
        assertThat(paymentAmount(orderId)).isEqualByComparingTo(new BigDecimal("81.00"));
        assertThat(String.valueOf(latestLog(orderId, "支付成功").get("detail")))
                .contains("赠送=10.00", "优惠=19.00", "应收=81.00");
    }

    @Test
    @DisplayName("收银员整单赠送 403（不能绕过 10% 上限）")
    void giftForbiddenForCashier() throws Exception {
        long tableId = seedTable("S-C02", 3);
        long orderId = seedOrder(tableId, 2, "20.00", lines(line("10.00", 2, 2)));
        long giftItemId = firstItemId(orderId);

        var response = settle(orderId, Map.of("method", 3, "giftItemIds", List.of(giftItemId)),
                cashierToken, null, null);
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(body(response).get("message").asText()).contains("不允许单品赠送", "店长");
        assertThat(orderStatus(orderId)).isEqualTo(2);
        assertThat(paidRecords(orderId)).isZero();
    }

    @Test
    @DisplayName("折扣阈值可断言：收银员 85 折 403，店长 85 折通过")
    void discountLimitByRole() throws Exception {
        long tableId = seedTable("S-C03", 3);
        long orderId = seedOrder(tableId, 2, "20.00", lines(line("10.00", 2, 2)));
        Map<String, Object> payload = Map.of("method", 3, "discountRate", new BigDecimal("0.85"));

        var cashier = settle(orderId, payload, cashierToken, null, null);
        assertThat(cashier.getStatus()).isEqualTo(403);
        assertThat(body(cashier).get("message").asText()).contains("上限", "10%");
        assertThat(orderStatus(orderId)).isEqualTo(2);

        JsonNode data = okSettleAs(orderId, payload, managerToken);
        assertThat(data.get("order").get("payAmount").decimalValue())
                .isEqualByComparingTo(new BigDecimal("17.00"));
        assertThat(data.get("order").get("discountAmount").decimalValue())
                .isEqualByComparingTo(new BigDecimal("3.00"));
    }

    // ------------------------------------------------------------------ 前置与边界

    @Test
    @DisplayName("桌台 2 直接结算：自动补做发起结账 2→3 后结算成功，日志含发起结账与支付成功，推送 3 与 4")
    void settleAutoChecksOutOrderedTable() throws Exception {
        long tableId = seedTable("S-D01", 2);
        long orderId = seedOrder(tableId, 2, "20.00", lines(line("10.00", 2, 2)));

        JsonNode data = okSettle(orderId, Map.of("method", 3));
        assertThat(data.get("order").get("status").asInt()).isEqualTo(3);
        assertThat(data.get("payment").get("status").asInt()).isEqualTo(1);
        assertThat(data.get("tableStatus").asInt()).isEqualTo(4);
        assertThat(tableStatus(tableId)).isEqualTo(4);
        assertThat(orderStatus(orderId)).isEqualTo(3);
        assertThat(paidRecords(orderId)).isEqualTo(1);
        assertThat(String.valueOf(latestTableLog(tableId, "发起结账").get("detail")))
                .contains("2→3", "结算时自动发起结账");
        assertThat(latestLog(orderId, "支付成功").get("username")).isEqualTo(cashierName);
        verify(pushService, times(1)).pushTableStatusAfterCommit(storeId, tableId, 3);
        verify(pushService, times(1)).pushTableStatusAfterCommit(storeId, tableId, 4);
    }

    @Test
    @DisplayName("未全部出餐直接结算 4002 并提示未出餐：同桌另有未出餐订单或目标订单未出餐都拒绝且不改状态")
    void settleRejectsWhenNotAllOrdersReady() throws Exception {
        long tableId = seedTable("S-D02", 2);
        long target = seedOrder(tableId, 2, "20.00", lines(line("10.00", 2, 2)));
        long cooking = seedOrder(tableId, 1, "30.00", lines(line("10.00", 3, 1)));

        var siblingNotReady = settle(target, Map.of("method", 3), cashierToken, null, null);
        assertThat(siblingNotReady.getStatus()).isEqualTo(400);
        assertThat(body(siblingNotReady).get("code").asInt()).isEqualTo(4002);
        assertThat(body(siblingNotReady).get("message").asText()).contains("仍有 1 张订单未出餐", "不允许结算");
        assertThat(tableStatus(tableId)).isEqualTo(2);
        assertThat(orderStatus(target)).isEqualTo(2);
        assertThat(orderStatus(cooking)).isEqualTo(1);
        assertThat(paidRecords(target)).isZero();

        // 目标订单自身未出餐（待接单）：桌台 2 时同样 4002 提示未出餐，而不是 4004
        long table2 = seedTable("S-D03", 2);
        long pending = seedOrder(table2, 0, "20.00", lines(line("10.00", 2, 0)));
        var selfNotReady = settle(pending, Map.of("method", 3), cashierToken, null, null);
        assertThat(selfNotReady.getStatus()).isEqualTo(400);
        assertThat(body(selfNotReady).get("code").asInt()).isEqualTo(4002);
        assertThat(body(selfNotReady).get("message").asText()).contains("仍有 1 张订单未出餐");
        assertThat(tableStatus(table2)).isEqualTo(2);
        assertThat(orderStatus(pending)).isZero();

        // 桌台已为 3 待结账时，订单未出餐仍按订单口径 4004（既有语义）
        long pendingTable = seedTable("S-D08", 3);
        long pendingOrder = seedOrder(pendingTable, 0, "20.00", lines(line("10.00", 2, 0)));
        var notReady = settle(pendingOrder, Map.of("method", 3), cashierToken, null, null);
        assertThat(notReady.getStatus()).isEqualTo(400);
        assertThat(body(notReady).get("code").asInt()).isEqualTo(4004);
        assertThat(body(notReady).get("message").asText()).contains("「待接单」", "不允许结算");
    }

    @Test
    @DisplayName("桌台 1/4 直接结算仍 4002（不自动开台/清台）；桌台 2 自动发起结账后结算失败整笔回滚")
    void settleRejectsOtherTableStatusAndRollsBackAutoCheckout() throws Exception {
        long openedTable = seedTable("S-D05", 1);
        long openedOrder = seedOrder(openedTable, 2, "20.00", lines(line("10.00", 2, 2)));
        var onOpened = settle(openedOrder, Map.of("method", 3), cashierToken, null, null);
        assertThat(onOpened.getStatus()).isEqualTo(400);
        assertThat(body(onOpened).get("code").asInt()).isEqualTo(4002);
        assertThat(body(onOpened).get("message").asText()).contains("「已开台」", "不允许结算");
        assertThat(tableStatus(openedTable)).isEqualTo(1);

        long cleanTable = seedTable("S-D06", 4);
        long cleanOrder = seedOrder(cleanTable, 2, "20.00", lines(line("10.00", 2, 2)));
        var onClean = settle(cleanOrder, Map.of("method", 3), cashierToken, null, null);
        assertThat(onClean.getStatus()).isEqualTo(400);
        assertThat(body(onClean).get("code").asInt()).isEqualTo(4002);
        assertThat(body(onClean).get("message").asText()).contains("「待清台」", "不允许结算");
        assertThat(tableStatus(cleanTable)).isEqualTo(4);

        // 桌台 2 自动发起结账后，折扣超限（收银员 85 折 403）整笔回滚：桌台仍 2，无「发起结账」日志
        long rollbackTable = seedTable("S-D07", 2);
        long rollbackOrder = seedOrder(rollbackTable, 2, "20.00", lines(line("10.00", 2, 2)));
        var overDiscount = settle(rollbackOrder, Map.of("method", 3, "discountRate", new BigDecimal("0.85")),
                cashierToken, null, null);
        assertThat(overDiscount.getStatus()).isEqualTo(403);
        assertThat(tableStatus(rollbackTable)).isEqualTo(2);
        assertThat(orderStatus(rollbackOrder)).isEqualTo(2);
        assertThat(paidRecords(rollbackOrder)).isZero();
        Integer checkoutLogs = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM operation_log WHERE store_id = ? AND object_id = ? AND action = '发起结账'",
                Integer.class, storeId, rollbackTable);
        assertThat(checkoutLogs).isZero();
    }

    @Test
    @DisplayName("全部明细已退（金额 0）不能结算：4001，不产生支付记录")
    void zeroAmountRejected() throws Exception {
        long tableId = seedTable("S-D03", 3);
        long orderId = seedOrder(tableId, 2, "0.00", lines(line("10.00", 1, 3)));
        var response = settle(orderId, Map.of("method", 3), cashierToken, null, null);
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(body(response).get("code").asInt()).isEqualTo(4001);
        assertThat(body(response).get("message").asText()).contains("订单金额为 0");
        assertThat(paidRecords(orderId)).isZero();
        assertThat(orderStatus(orderId)).isEqualTo(2);
    }

    @Test
    @DisplayName("同桌多单（未手动发起结账）：直接结算首单自动 2→3 且桌台仍为 3，末单支付后才 3→4")
    void multiOrderTableStaysPendingPaymentUntilLastPaid() throws Exception {
        long tableId = seedTable("S-D04", 2);
        long first = seedOrder(tableId, 2, "20.00", lines(line("10.00", 2, 2)));
        long second = seedOrder(tableId, 2, "30.00", lines(line("10.00", 3, 2)));

        assertThat(tableStatus(tableId)).isEqualTo(2);

        JsonNode firstPaid = okSettle(first, Map.of("method", 3));
        assertThat(firstPaid.get("tableStatus").asInt()).isEqualTo(3);
        assertThat(tableStatus(tableId)).isEqualTo(3);

        JsonNode secondPaid = okSettle(second, Map.of("method", 3));
        assertThat(secondPaid.get("tableStatus").asInt()).isEqualTo(4);
        assertThat(tableStatus(tableId)).isEqualTo(4);
        assertThat(paidRecords(first)).isEqualTo(1);
        assertThat(paidRecords(second)).isEqualTo(1);
    }

    // ------------------------------------------------------------------ 权限与门店

    @Test
    @DisplayName("结算权限：401；总部 403；storeId 参数/头 4001；总部+storeId 先 4001；无 order:settle 不可构造")
    void settlePermissionAndStoreId() throws Exception {
        long tableId = seedTable("S-E01", 3);
        long orderId = seedOrder(tableId, 2, "20.00", lines(line("10.00", 2, 2)));

        var anonymous = mockMvc.perform(post("/api/pos/order/" + orderId + "/settle")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("method", 3))))
                .andReturn().getResponse();
        assertThat(anonymous.getStatus()).isEqualTo(401);

        String hq = hqToken();
        var hqSettle = settle(orderId, Map.of("method", 3), hq, null, null);
        assertThat(hqSettle.getStatus()).isEqualTo(403);
        assertThat(body(hqSettle).get("message").asText()).contains("总部");

        var withParam = settle(orderId, Map.of("method", 3), cashierToken, null, String.valueOf(storeId));
        assertThat(withParam.getStatus()).isEqualTo(400);
        assertThat(body(withParam).get("code").asInt()).isEqualTo(4001);

        var withHeader = settle(orderId, Map.of("method", 3), cashierToken, -1L, null);
        assertThat(withHeader.getStatus()).isEqualTo(400);
        assertThat(body(withHeader).get("code").asInt()).isEqualTo(4001);

        var hqWithStore = settle(orderId, Map.of("method", 3), hq, null, String.valueOf(storeId));
        assertThat(hqWithStore.getStatus()).isEqualTo(400);
        assertThat(body(hqWithStore).get("code").asInt()).isEqualTo(4001);
    }

    // ------------------------------------------------------------------ 辅助

    private Map<String, Object> line(String price, int quantity, int status) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("price", new BigDecimal(price));
        line.put("quantity", quantity);
        line.put("status", status);
        return line;
    }

    @SafeVarargs
    private List<Map<String, Object>> lines(Map<String, Object>... lines) {
        return List.of(lines);
    }

    /**
     * 造订单与明细：total/pay 由明细合计得到（与结算前口径一致），updated_at 取 NOW()。
     *
     * @param tableStatus 仅用于语义清晰；订单本身按 nextStatus 写
     */
    private long seedOrder(long tableId, int nextStatus, String payAmount, List<Map<String, Object>> lines) {
        String orderNo = storeCode + LocalDate.now().format(DAY)
                + String.format("%04d", SEQ.incrementAndGet());
        jdbcTemplate.update("INSERT INTO biz_order (order_no, store_id, table_id, table_no, source, status, "
                        + "guest_count, total_amount, discount_amount, pay_amount, remark, idempotent_key, "
                        + "created_at, updated_at, deleted) VALUES (?, ?, ?, ?, 2, ?, 1, ?, 0.00, ?, '', ?, NOW(), NOW(), 0)",
                orderNo, storeId, tableId, tableNo(tableId), nextStatus, payAmount, payAmount,
                "p12-" + orderNo);
        Long orderId = jdbcTemplate.queryForObject("SELECT id FROM biz_order WHERE order_no = ?",
                Long.class, orderNo);
        for (Map<String, Object> line : lines) {
            BigDecimal price = (BigDecimal) line.get("price");
            int quantity = (Integer) line.get("quantity");
            int status = (Integer) line.get("status");
            BigDecimal amount = price.multiply(BigDecimal.valueOf(quantity)).setScale(2, java.math.RoundingMode.HALF_UP);
            jdbcTemplate.update("INSERT INTO order_item (store_id, order_id, order_no, dish_id, dish_name, sku_id, "
                            + "sku_name, price, quantity, amount, remark, status, created_at, updated_at, deleted) "
                            + "VALUES (?, ?, ?, 0, '测试菜', 0, '', ?, ?, ?, '', ?, NOW(), NOW(), 0)",
                    storeId, orderId, orderNo, price, quantity, amount, status);
        }
        return orderId;
    }

    private String tableNo(long tableId) {
        return jdbcTemplate.queryForObject("SELECT table_no FROM dining_table WHERE id = ?", String.class, tableId);
    }

    private long firstItemId(long orderId) {
        return jdbcTemplate.queryForObject("SELECT id FROM order_item WHERE order_id = ? ORDER BY id LIMIT 1",
                Long.class, orderId);
    }

    private JsonNode okCheckout(long tableId) throws Exception {
        var response = checkout(tableId, cashierToken, null, null);
        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        return body(response).get("data");
    }

    private org.springframework.mock.web.MockHttpServletResponse checkout(long tableId, String token,
                                                                          Long headerStore, String paramStore)
            throws Exception {
        return submitJson("/api/pos/order/checkout", token, Map.of("tableId", tableId), headerStore, paramStore);
    }

    private JsonNode okSettle(long orderId, Map<String, Object> payload) throws Exception {
        return okSettleAs(orderId, payload, cashierToken);
    }

    private JsonNode okSettleAs(long orderId, Map<String, Object> payload, String token) throws Exception {
        var response = settle(orderId, payload, token, null, null);
        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        return body(response).get("data");
    }

    private org.springframework.mock.web.MockHttpServletResponse settle(long orderId, Map<String, Object> payload,
                                                                        String token, Long headerStore,
                                                                        String paramStore) throws Exception {
        return submitJson("/api/pos/order/" + orderId + "/settle", token, payload, headerStore, paramStore);
    }

    private JsonNode okMockSuccess(String payNo) throws Exception {
        var response = submitJson("/api/pos/pay/" + payNo + "/mock-success", cashierToken, null, null, null);
        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        return body(response).get("data");
    }

    private org.springframework.mock.web.MockHttpServletResponse submitJson(String path, String token,
                                                                           Map<String, Object> payload,
                                                                           Long headerStore, String paramStore)
            throws Exception {
        MockHttpServletRequestBuilder request = post(path).header("Authorization", "Bearer " + token);
        if (payload != null) {
            request = request.contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(payload));
        }
        if (headerStore != null) {
            request = request.header("X-Store-Id", String.valueOf(headerStore));
        }
        if (paramStore != null) {
            request = request.param("storeId", paramStore);
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private long seedStore(String code) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id IN (SELECT id FROM store WHERE store_code = ?)",
                code);
        jdbcTemplate.update("DELETE FROM store WHERE store_code = ?", code);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, "
                + "deleted) VALUES (?, 'I12 结算店', '', '', 1, 0, 0)", code);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, code);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        createdStores.add(id);
        return id;
    }

    private long seedTable(String tableNo, int status) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ? AND table_no = ?", storeId, tableNo);
        jdbcTemplate.update("INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) "
                + "VALUES (?, ?, 'I-12 结算区', ?, 4, 0)", storeId, tableNo, status);
        return jdbcTemplate.queryForObject("SELECT id FROM dining_table WHERE store_id = ? AND table_no = ? "
                + "AND deleted = 0", Long.class, storeId, tableNo);
    }

    private Credential tokenFor(String role, String templateUsername, String password, String realName)
            throws Exception {
        String username = "p12s_" + storeId + "_" + role.toLowerCase() + "_" + (System.nanoTime() % 1000);
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                        + "status, deleted) SELECT ?, password, ?, '', ?, ?, 1, 0 FROM sys_user WHERE username = ?",
                username, realName, role, storeId, templateUsername);
        Long userId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        createdUsers.add(userId);
        return new Credential(username, login(username, password));
    }

    private String hqToken() throws Exception {
        String username = "p12s_hq_" + (System.nanoTime() % 1000);
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                        + "status, deleted) SELECT ?, password, 'I12 总部', '', 'HQ_ADMIN', 0, 1, 0 "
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
        JsonNode data = body(content).get("data");
        assertThat(data).as("登录应成功: %s", content).isNotNull();
        return data.get("token").asText();
    }

    private record Credential(String username, String token) {
    }

    private int tableStatus(long tableId) {
        return jdbcTemplate.queryForObject("SELECT status FROM dining_table WHERE id = ?", Integer.class, tableId);
    }

    private int orderStatus(long orderId) {
        return jdbcTemplate.queryForObject("SELECT status FROM biz_order WHERE id = ?", Integer.class, orderId);
    }

    private String orderNo(long orderId) {
        return jdbcTemplate.queryForObject("SELECT order_no FROM biz_order WHERE id = ?", String.class, orderId);
    }

    private BigDecimal payAmount(long orderId) {
        return jdbcTemplate.queryForObject("SELECT pay_amount FROM biz_order WHERE id = ?",
                BigDecimal.class, orderId);
    }

    private BigDecimal paymentAmount(long orderId) {
        return jdbcTemplate.queryForObject("SELECT amount FROM payment_record WHERE order_id = ? AND status = 1",
                BigDecimal.class, orderId);
    }

    private int paymentStatus(String payNo) {
        return jdbcTemplate.queryForObject("SELECT status FROM payment_record WHERE pay_no = ?",
                Integer.class, payNo);
    }

    private int paidRecords(long orderId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM payment_record WHERE order_id = ? AND status = 1",
                Integer.class, orderId);
    }

    private Map<String, Object> latestLog(long orderId, String action) {
        return jdbcTemplate.queryForMap("SELECT * FROM operation_log WHERE store_id = ? AND object_id = ? "
                + "AND action = ? ORDER BY id DESC LIMIT 1", storeId, orderId, action);
    }

    private Map<String, Object> latestTableLog(long tableId, String action) {
        return jdbcTemplate.queryForMap("SELECT * FROM operation_log WHERE store_id = ? AND object_id = ? "
                + "AND action = ? ORDER BY id DESC LIMIT 1", storeId, tableId, action);
    }

    private JsonNode body(org.springframework.mock.web.MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode body(String json) throws Exception {
        return objectMapper.readTree(json);
    }
}