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
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * I-13 小票契约测试：内容与订单逐项一致、支付方式取 status=1、收银员回退链（含软删账号）、
 * 未结账 4004、他店 403 / 404、门店参数 4001、重打写日志且不动支付记录、补打入口。
 * <p>
 * 只写测试库 {@code catering_order_test_iso}（REDIS_DB=1），{@code @AfterEach} 精确清理。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PosReceiptTest {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private long storeId;
    private String storeCode;
    private String cashierToken;
    private String cashierName;
    private long cashierId;
    private final List<Long> createdStores = new ArrayList<>();
    private final List<Long> createdUsers = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        storeCode = "S13R" + (System.nanoTime() % 100_000);
        storeId = seedStore(storeCode, "I13 小票店");
        Credential cashier = tokenFor(storeId, "CASHIER", "cashier01", "Cashier@123", "I13 收银员");
        cashierToken = cashier.token();
        cashierName = cashier.username();
        cashierId = cashier.id();
    }

    @AfterEach
    void cleanUp() {
        List<Long> stores = new ArrayList<>(createdStores);
        stores.add(storeId);
        for (Long id : stores) {
            jdbcTemplate.update("DELETE FROM member_transaction WHERE store_id = ?", id);
            jdbcTemplate.update("DELETE FROM member WHERE store_id = ?", id);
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

    // ------------------------------------------------------------------ 内容

    @Test
    @DisplayName("小票逐项一致：门店/桌号/订单号/两个时间/明细/合计优惠应收/支付方式/收银员；首次 printCount=0")
    void receiptMatchesSettledOrder() throws Exception {
        long tableId = seedTable("S13-A01", 4);
        String orderNo = "S13" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        long orderId = seedOrder(tableId, orderNo, 3, "24.00", "3.00", "21.00", true);
        addItem(orderId, orderNo, "宫保鸡丁", "特辣", "10.00", 2, 2);
        addItem(orderId, orderNo, "米饭", "", "4.00", 1, 2);
        seedPayment(orderId, orderNo, 3, 1, "21.00", cashierId);

        var response = receipt(orderId, cashierToken, null, null);
        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        JsonNode data = body(response).get("data");

        assertThat(data.get("storeName").asText()).isEqualTo("I13 小票店");
        assertThat(data.get("tableNo").asText()).isEqualTo("S13-A01");
        assertThat(data.get("orderNo").asText()).isEqualTo(orderNo);
        assertThat(data.get("createdAt").asText()).matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}");
        assertThat(data.get("settledAt").asText()).matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}");
        assertThat(data.get("printedAt").asText()).matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}");

        JsonNode items = data.get("items");
        assertThat(items.size()).isEqualTo(2);
        assertThat(items.get(0).get("dishName").asText()).isEqualTo("宫保鸡丁");
        assertThat(items.get(0).get("skuName").asText()).isEqualTo("特辣");
        assertThat(items.get(0).get("quantity").asInt()).isEqualTo(2);
        assertThat(items.get(0).get("price").decimalValue()).isEqualByComparingTo(new BigDecimal("10.00"));
        assertThat(items.get(0).get("amount").decimalValue()).isEqualByComparingTo(new BigDecimal("20.00"));
        assertThat(items.get(1).get("dishName").asText()).isEqualTo("米饭");

        assertThat(data.get("totalAmount").decimalValue()).isEqualByComparingTo(new BigDecimal("24.00"));
        assertThat(data.get("discountAmount").decimalValue()).isEqualByComparingTo(new BigDecimal("3.00"));
        assertThat(data.get("payAmount").decimalValue()).isEqualByComparingTo(new BigDecimal("21.00"));
        assertThat(data.get("paymentMethod").asInt()).isEqualTo(3);
        assertThat(data.get("paymentMethodLabel").asText()).isEqualTo("现金");
        assertThat(data.get("mockPayment").asBoolean()).isFalse();
        assertThat(data.get("cashier").asText()).isEqualTo("I13 收银员");
        assertThat(data.get("printCount").asInt()).isZero();
        assertThat(body(response).toString()).doesNotContain("password", "token");
    }

    @Test
    @DisplayName("已退明细（status=3）不出现在小票里；金额仍取订单落库值")
    void refundedItemsExcludedFromReceipt() throws Exception {
        long tableId = seedTable("S13-A02", 4);
        String orderNo = "S13" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        long orderId = seedOrder(tableId, orderNo, 3, "24.00", "0.00", "24.00", true);
        addItem(orderId, orderNo, "已退的鱼", "微辣", "20.00", 1, 3);
        addItem(orderId, orderNo, "米饭", "", "4.00", 1, 2);
        seedPayment(orderId, orderNo, 3, 1, "24.00", cashierId);

        JsonNode data = body(receipt(orderId, cashierToken, null, null)).get("data");
        assertThat(data.get("items").size()).isEqualTo(1);
        assertThat(data.get("items").get(0).get("dishName").asText()).isEqualTo("米饭");
        assertThat(data.get("totalAmount").decimalValue()).isEqualByComparingTo(new BigDecimal("24.00"));
        assertThat(data.get("payAmount").decimalValue()).isEqualByComparingTo(new BigDecimal("24.00"));
    }

    @Test
    @DisplayName("支付方式取 status=1 的最新一条：待支付/已关闭残留单不干扰")
    void paymentMethodUsesPaidRecordOnly() throws Exception {
        long tableId = seedTable("S13-A03", 4);
        String orderNo = "S13" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        long orderId = seedOrder(tableId, orderNo, 3, "20.00", "0.00", "20.00", true);
        addItem(orderId, orderNo, "测试菜", "", "20.00", 1, 2);
        seedPayment(orderId, orderNo, 1, 0, "20.00", cashierId);
        seedPayment(orderId, orderNo, 4, 2, "20.00", cashierId);
        seedPayment(orderId, orderNo, 3, 1, "20.00", cashierId);
        seedPayment(orderId, orderNo, 1, 0, "20.00", cashierId);

        JsonNode data = body(receipt(orderId, cashierToken, null, null)).get("data");
        assertThat(data.get("paymentMethod").asInt()).isEqualTo(3);
        assertThat(data.get("paymentMethodLabel").asText()).isEqualTo("现金");
        assertThat(data.get("mockPayment").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("微信/支付宝已支付记录标记为模拟支付（小票页脚据此提示）")
    void mockPaymentFlagForWechat() throws Exception {
        long tableId = seedTable("S13-A04", 4);
        String orderNo = "S13" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        long orderId = seedOrder(tableId, orderNo, 3, "20.00", "0.00", "20.00", true);
        addItem(orderId, orderNo, "测试菜", "", "20.00", 1, 2);
        seedPayment(orderId, orderNo, 1, 1, "20.00", cashierId);

        JsonNode data = body(receipt(orderId, cashierToken, null, null)).get("data");
        assertThat(data.get("paymentMethodLabel").asText()).isEqualTo("微信");
        assertThat(data.get("mockPayment").asBoolean()).isTrue();
    }

    // ------------------------------------------------------------------ 收银员回退链

    @Test
    @DisplayName("操作人账号被软删：改用店长令牌仍能打印，收银员取被删账号的姓名（selectRawById 不过滤 deleted）")
    void cashierFallsBackWhenOperatorSoftDeleted() throws Exception {
        String managerToken = tokenFor(storeId, "MANAGER", "manager01", "Store@123", "I13 店长").token();
        long tableId = seedTable("S13-B01", 4);
        String orderNo = "S13" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        long orderId = seedOrder(tableId, orderNo, 3, "20.00", "0.00", "20.00", true);
        addItem(orderId, orderNo, "测试菜", "", "20.00", 1, 2);
        seedPayment(orderId, orderNo, 3, 1, "20.00", cashierId);
        // 认证过滤器会拒绝已软删账号的令牌，因此用店长令牌查询；小票上的收银员仍应是结算人（被删的收银员）
        jdbcTemplate.update("UPDATE sys_user SET deleted = 1 WHERE id = ?", cashierId);

        var response = receipt(orderId, managerToken, null, null);
        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        assertThat(body(response).get("data").get("cashier").asText())
                .isEqualTo("I13 收银员")
                .isNotEqualTo("I13 店长");
    }

    @Test
    @DisplayName("操作人主键缺失（operator_id=0）：回退到当前令牌姓名")
    void cashierFallsBackToTokenWhenOperatorMissing() throws Exception {
        long tableId = seedTable("S13-B02", 4);
        String orderNo = "S13" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        long orderId = seedOrder(tableId, orderNo, 3, "20.00", "0.00", "20.00", true);
        addItem(orderId, orderNo, "测试菜", "", "20.00", 1, 2);
        seedPayment(orderId, orderNo, 3, 1, "20.00", 0L);

        JsonNode data = body(receipt(orderId, cashierToken, null, null)).get("data");
        assertThat(data.get("cashier").asText()).isEqualTo("I13 收银员");
    }

    // ------------------------------------------------------------------ 状态与权限

    @Test
    @DisplayName("未结账订单 4004：message 带当前标签，data=null；打印日志同样拒绝")
    void rejectUnsettledOrder() throws Exception {
        long tableId = seedTable("S13-C01", 3);
        String orderNo = "S13" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        long orderId = seedOrder(tableId, orderNo, 2, "20.00", "0.00", "20.00", false);
        addItem(orderId, orderNo, "测试菜", "", "20.00", 1, 2);

        var response = receipt(orderId, cashierToken, null, null);
        assertThat(response.getStatus()).isEqualTo(400);
        JsonNode body = body(response);
        assertThat(body.get("code").asInt()).isEqualTo(4004);
        assertThat(body.get("message").asText()).contains("「已出餐」", "不允许打印小票");
        assertThat(body.get("data").isNull()).isTrue();

        var log = log(orderId, cashierToken, "PRINTED", null, null);
        assertThat(log.getStatus()).isEqualTo(400);
        assertThat(body(log).get("code").asInt()).isEqualTo(4004);
    }

    @Test
    @DisplayName("不存在 404；他店订单 403")
    void notFoundAndOtherStore() throws Exception {
        var missing = receipt(9_999_999L, cashierToken, null, null);
        assertThat(missing.getStatus()).isEqualTo(404);

        long otherStore = seedStore("S13X" + (System.nanoTime() % 100_000), "I13 他店");
        long otherTable = seedTable(otherStore, "S13-X01", 4);
        String otherNo = "S13" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        long otherOrder = seedOrder(otherTable, otherNo, 3, "10.00", "0.00", "10.00", true);
        seedPayment(otherOrder, otherNo, 3, 1, "10.00", 0L);

        var forbidden = receipt(otherOrder, cashierToken, null, null);
        assertThat(forbidden.getStatus()).isEqualTo(403);
        assertThat(body(forbidden).get("code").asInt()).isEqualTo(403);
    }

    @Test
    @DisplayName("权限与门店口径：401 / 总部 403 / 总部+storeId 先 4001 / 参数与头各 4001")
    void storeScopeAndPermissions() throws Exception {
        long tableId = seedTable("S13-C02", 4);
        String orderNo = "S13" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        long orderId = seedOrder(tableId, orderNo, 3, "20.00", "0.00", "20.00", true);
        addItem(orderId, orderNo, "测试菜", "", "20.00", 1, 2);
        seedPayment(orderId, orderNo, 3, 1, "20.00", cashierId);

        var anonymous = mockMvc.perform(get("/api/pos/order/" + orderId + "/receipt"))
                .andReturn().getResponse();
        assertThat(anonymous.getStatus()).isEqualTo(401);

        String hq = hqToken();
        var hqResponse = receipt(orderId, hq, null, null);
        assertThat(hqResponse.getStatus()).isEqualTo(403);

        var hqWithStore = receipt(orderId, hq, null, String.valueOf(storeId));
        assertThat(hqWithStore.getStatus()).isEqualTo(400);
        assertThat(body(hqWithStore).get("code").asInt()).isEqualTo(4001);

        var withParam = receipt(orderId, cashierToken, null, String.valueOf(storeId));
        assertThat(withParam.getStatus()).isEqualTo(400);
        assertThat(body(withParam).get("code").asInt()).isEqualTo(4001);

        var withHeader = receipt(orderId, cashierToken, storeId, null);
        assertThat(withHeader.getStatus()).isEqualTo(400);
        assertThat(body(withHeader).get("code").asInt()).isEqualTo(4001);

        var logWithParam = log(orderId, cashierToken, "PRINTED", null, String.valueOf(storeId));
        assertThat(logWithParam.getStatus()).isEqualTo(400);
        assertThat(body(logWithParam).get("code").asInt()).isEqualTo(4001);
    }

    // ------------------------------------------------------------------ 打印记录

    @Test
    @DisplayName("首次打印=打印小票/第1次；重打=重打小票/第2次；支付记录与订单状态不变；printCount 递增")
    void printLogFirstThenReprint() throws Exception {
        long tableId = seedTable("S13-D01", 4);
        String orderNo = "S13" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        long orderId = seedOrder(tableId, orderNo, 3, "24.00", "3.00", "21.00", true);
        addItem(orderId, orderNo, "宫保鸡丁", "特辣", "10.00", 2, 2);
        addItem(orderId, orderNo, "米饭", "", "4.00", 1, 2);
        seedPayment(orderId, orderNo, 3, 1, "21.00", cashierId);

        var first = log(orderId, cashierToken, "PRINTED", null, null);
        assertThat(first.getStatus()).as(body(first).toString()).isEqualTo(200);
        JsonNode firstData = body(first).get("data");
        assertThat(firstData.get("printCount").asInt()).isEqualTo(1);
        assertThat(firstData.get("action").asText()).isEqualTo("打印小票");
        assertThat(firstData.get("printedAt").asText()).matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}");

        Map<String, Object> firstLog = latestLog(orderId);
        assertThat(firstLog.get("action")).isEqualTo("打印小票");
        assertThat(firstLog.get("object_type")).isEqualTo("biz_order");
        assertThat(((Number) firstLog.get("object_id")).longValue()).isEqualTo(orderId);
        assertThat(firstLog.get("username")).isEqualTo(cashierName);
        String firstDetail = String.valueOf(firstLog.get("detail"));
        assertThat(firstDetail).contains(orderNo, "第1次打印", "结果=PRINTED", "明细2行", "应收=21.00");

        assertThat(paymentCount(orderId)).isEqualTo(1);
        assertThat(orderStatus(orderId)).isEqualTo(3);
        assertThat(tableStatus(tableId)).isEqualTo(4);

        JsonNode afterFirst = body(receipt(orderId, cashierToken, null, null)).get("data");
        assertThat(afterFirst.get("printCount").asInt()).isEqualTo(1);

        var second = log(orderId, cashierToken, "BLOCKED", null, null);
        JsonNode secondData = body(second).get("data");
        assertThat(secondData.get("printCount").asInt()).isEqualTo(2);
        assertThat(secondData.get("action").asText()).isEqualTo("重打小票");
        assertThat(String.valueOf(latestLog(orderId).get("detail")))
                .contains("第2次打印", "结果=BLOCKED");

        assertThat(paymentCount(orderId)).isEqualTo(1);
        assertThat(paidAmount(orderId)).isEqualByComparingTo(new BigDecimal("21.00"));
        assertThat(orderStatus(orderId)).isEqualTo(3);
        assertThat(countLogs(orderId)).isEqualTo(2);
    }

    @Test
    @DisplayName("打印结果校验：非法值 4001；缺字段 4001；小写/带空格被规范化接受")
    void printLogValidation() throws Exception {
        long tableId = seedTable("S13-D02", 4);
        String orderNo = "S13" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        long orderId = seedOrder(tableId, orderNo, 3, "20.00", "0.00", "20.00", true);
        addItem(orderId, orderNo, "测试菜", "", "20.00", 1, 2);
        seedPayment(orderId, orderNo, 3, 1, "20.00", cashierId);

        var invalid = log(orderId, cashierToken, "DONE", null, null);
        assertThat(invalid.getStatus()).isEqualTo(400);
        assertThat(body(invalid).get("code").asInt()).isEqualTo(4001);

        var missing = submitJson("/api/pos/order/" + orderId + "/receipt/log", cashierToken,
                objectMapper.writeValueAsString(Map.of()), null, null);
        assertThat(missing.getStatus()).isEqualTo(400);
        assertThat(body(missing).get("code").asInt()).isEqualTo(4001);

        var normalized = log(orderId, cashierToken, " printed ", null, null);
        assertThat(normalized.getStatus()).as(body(normalized).toString()).isEqualTo(200);
        assertThat(body(normalized).get("data").get("printCount").asInt()).isEqualTo(1);
        assertThat(String.valueOf(latestLog(orderId).get("detail"))).contains("结果=PRINTED");
    }

    // ------------------------------------------------------------------ 补打入口

    @Test
    @DisplayName("last-settled 只返回定位字段：取最近一张已结账；无则 404；他店桌台 403；带 storeId 4001")
    void lastSettledLookup() throws Exception {
        long tableId = seedTable("S13-E01", 4);
        String olderNo = "S13" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        long older = seedOrder(tableId, olderNo, 3, "10.00", "0.00", "10.00", true);
        String newerNo = "S13" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        long newer = seedOrder(tableId, newerNo, 3, "12.00", "0.00", "12.00", true);
        jdbcTemplate.update("UPDATE biz_order SET settled_at = DATE_SUB(NOW(), INTERVAL 10 MINUTE) WHERE id = ?", older);
        jdbcTemplate.update("UPDATE biz_order SET settled_at = DATE_SUB(NOW(), INTERVAL 1 MINUTE) WHERE id = ?", newer);

        var response = mockMvc.perform(get("/api/pos/order/table/" + tableId + "/last-settled")
                        .header("Authorization", "Bearer " + cashierToken))
                .andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
        JsonNode data = body(response).get("data");
        assertThat(data.size()).isEqualTo(3);
        assertThat(data.get("orderId").asLong()).isEqualTo(newer);
        assertThat(data.get("orderNo").asText()).isEqualTo(newerNo);
        assertThat(data.get("settledAt").asText()).matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}");

        long emptyTable = seedTable("S13-E02", 0);
        var empty = mockMvc.perform(get("/api/pos/order/table/" + emptyTable + "/last-settled")
                        .header("Authorization", "Bearer " + cashierToken))
                .andReturn().getResponse();
        assertThat(empty.getStatus()).isEqualTo(404);
        assertThat(body(empty).get("code").asInt()).isEqualTo(404);

        long otherStore = seedStore("S13Y" + (System.nanoTime() % 100_000), "I13 他店补打");
        long otherTable = seedTable(otherStore, "S13-Y01", 0);
        var other = mockMvc.perform(get("/api/pos/order/table/" + otherTable + "/last-settled")
                        .header("Authorization", "Bearer " + cashierToken))
                .andReturn().getResponse();
        assertThat(other.getStatus()).isEqualTo(403);

        var withParam = mockMvc.perform(get("/api/pos/order/table/" + tableId + "/last-settled")
                        .header("Authorization", "Bearer " + cashierToken)
                        .param("storeId", String.valueOf(storeId)))
                .andReturn().getResponse();
        assertThat(withParam.getStatus()).isEqualTo(400);
        assertThat(body(withParam).get("code").asInt()).isEqualTo(4001);
    }

    // ------------------------------------------------------------------ 会员储值小票（I-25）

    @Test
    @DisplayName("储值单小票：memberPhoneMasked 为 11 位掩码，memberBalanceAfter 取本单消费流水 balance_after（后续消费不改写历史）")
    void memberReceiptShowsMaskedPhoneAndConsumptionBalance() throws Exception {
        long tableId = seedTable("S13-M01", 4);
        String orderNo = "S13" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        long orderId = seedOrder(tableId, orderNo, 3, "21.00", "0.00", "21.00", true);
        addItem(orderId, orderNo, "水煮鱼", "", "21.00", 1, 2);
        seedPayment(orderId, orderNo, 5, 1, "21.00", cashierId);
        long memberId = seedMember(storeId, "13812345678", "I25 会员", "50.00", 1);
        seedMemberTx(storeId, memberId, 2, "21.00", "79.00", orderId, orderNo);
        // 本单之后又发生消费：member.balance 已降到 50.00，且另有流水 balance_after=50.00
        seedMemberTx(storeId, memberId, 2, "29.00", "50.00", 0L, "S13-LATER");

        var response = receipt(orderId, cashierToken, null, null);
        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        JsonNode data = body(response).get("data");
        assertThat(data.get("paymentMethod").asInt()).isEqualTo(5);
        assertThat(data.get("paymentMethodLabel").asText()).isEqualTo("会员储值");
        assertThat(data.get("mockPayment").asBoolean()).isFalse();
        assertThat(data.get("memberPhoneMasked").asText()).isEqualTo("138****5678");
        assertThat(data.get("memberBalanceAfter").decimalValue()).isEqualByComparingTo(new BigDecimal("79.00"));
    }

    @Test
    @DisplayName("非储值支付（现金/微信）：memberPhoneMasked 与 memberBalanceAfter 固定为 null")
    void nonMemberReceiptHasNullMemberFields() throws Exception {
        long tableId = seedTable("S13-M02", 4);
        String cashNo = "S13" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        long cashOrder = seedOrder(tableId, cashNo, 3, "12.00", "0.00", "12.00", true);
        addItem(cashOrder, cashNo, "测试菜", "", "12.00", 1, 2);
        seedPayment(cashOrder, cashNo, 3, 1, "12.00", cashierId);

        JsonNode cash = body(receipt(cashOrder, cashierToken, null, null)).get("data");
        assertThat(cash.has("memberPhoneMasked")).isTrue();
        assertThat(cash.get("memberPhoneMasked").isNull()).isTrue();
        assertThat(cash.get("memberBalanceAfter").isNull()).isTrue();

        String wechatNo = "S13" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        long wechatOrder = seedOrder(tableId, wechatNo, 3, "15.00", "0.00", "15.00", true);
        addItem(wechatOrder, wechatNo, "测试菜", "", "15.00", 1, 2);
        seedPayment(wechatOrder, wechatNo, 1, 1, "15.00", cashierId);

        JsonNode wechat = body(receipt(wechatOrder, cashierToken, null, null)).get("data");
        assertThat(wechat.get("paymentMethod").asInt()).isEqualTo(1);
        assertThat(wechat.get("memberPhoneMasked").isNull()).isTrue();
        assertThat(wechat.get("memberBalanceAfter").isNull()).isTrue();
    }

    @Test
    @DisplayName("储值单查不到 type=2 消费流水：仍返回 200，两字段为 null，不抛 5000（仅有充值流水不算）")
    void memberReceiptWithoutPayTransactionDegradesToNull() throws Exception {
        long tableId = seedTable("S13-M03", 4);
        String orderNo = "S13" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        long orderId = seedOrder(tableId, orderNo, 3, "20.00", "0.00", "20.00", true);
        addItem(orderId, orderNo, "测试菜", "", "20.00", 1, 2);
        seedPayment(orderId, orderNo, 5, 1, "20.00", cashierId);
        long memberId = seedMember(storeId, "13900001111", "I25 无流水会员", "100.00", 1);
        seedMemberTx(storeId, memberId, 1, "100.00", "100.00", 0L, "");

        var response = receipt(orderId, cashierToken, null, null);
        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(200);
        JsonNode data = body(response).get("data");
        assertThat(data.get("paymentMethod").asInt()).isEqualTo(5);
        assertThat(data.get("memberPhoneMasked").isNull()).isTrue();
        assertThat(data.get("memberBalanceAfter").isNull()).isTrue();
    }

    @Test
    @DisplayName("非 11 位手机号统一掩码 ****；流水对应会员缺失时仅会员卡号置 null、余额仍取流水")
    void memberPhoneMaskingAndMissingMemberDegradeIndependently() throws Exception {
        long tableId = seedTable("S13-M04", 4);
        String shortPhoneNo = "S13" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        long shortPhoneOrder = seedOrder(tableId, shortPhoneNo, 3, "10.00", "0.00", "10.00", true);
        addItem(shortPhoneOrder, shortPhoneNo, "测试菜", "", "10.00", 1, 2);
        seedPayment(shortPhoneOrder, shortPhoneNo, 5, 1, "10.00", cashierId);
        long memberId = seedMember(storeId, "12345", "I25 短号会员", "90.00", 1);
        seedMemberTx(storeId, memberId, 2, "10.00", "90.00", shortPhoneOrder, shortPhoneNo);

        JsonNode shortData = body(receipt(shortPhoneOrder, cashierToken, null, null)).get("data");
        assertThat(shortData.get("memberPhoneMasked").asText()).isEqualTo("****");
        assertThat(shortData.get("memberBalanceAfter").decimalValue()).isEqualByComparingTo(new BigDecimal("90.00"));

        String missingNo = "S13" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
        long missingOrder = seedOrder(tableId, missingNo, 3, "18.00", "0.00", "18.00", true);
        addItem(missingOrder, missingNo, "测试菜", "", "18.00", 1, 2);
        seedPayment(missingOrder, missingNo, 5, 1, "18.00", cashierId);
        seedMemberTx(storeId, 9_999_999L, 2, "18.00", "72.00", missingOrder, missingNo);

        var missingResponse = receipt(missingOrder, cashierToken, null, null);
        assertThat(missingResponse.getStatus()).as(body(missingResponse).toString()).isEqualTo(200);
        JsonNode missingData = body(missingResponse).get("data");
        assertThat(missingData.get("memberPhoneMasked").isNull()).isTrue();
        assertThat(missingData.get("memberBalanceAfter").decimalValue()).isEqualByComparingTo(new BigDecimal("72.00"));
    }

    // ------------------------------------------------------------------ 辅助

    private long seedStore(String code, String name) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id IN (SELECT id FROM store WHERE store_code = ?)",
                code);
        jdbcTemplate.update("DELETE FROM store WHERE store_code = ?", code);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, "
                + "deleted) VALUES (?, ?, '示例市示例区示例路 1 号', '0551-00000001', 1, 0, 0)", code, name);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, code);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        createdStores.add(id);
        return id;
    }

    private long seedTable(String tableNo, int status) {
        return seedTable(storeId, tableNo, status);
    }

    private long seedTable(long ownerStoreId, String tableNo, int status) {
        jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ? AND table_no = ?", ownerStoreId, tableNo);
        jdbcTemplate.update("INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) "
                + "VALUES (?, ?, 'I-13 小票区', ?, 4, 0)", ownerStoreId, tableNo, status);
        return jdbcTemplate.queryForObject("SELECT id FROM dining_table WHERE store_id = ? AND table_no = ? "
                + "AND deleted = 0", Long.class, ownerStoreId, tableNo);
    }

    private long seedOrder(long tableId, String orderNo, int status, String total, String discount,
                           String pay, boolean settled) {
        String tableNo = jdbcTemplate.queryForObject("SELECT table_no FROM dining_table WHERE id = ?",
                String.class, tableId);
        Long ownerStoreId = jdbcTemplate.queryForObject("SELECT store_id FROM dining_table WHERE id = ?",
                Long.class, tableId);
        jdbcTemplate.update("INSERT INTO biz_order (order_no, store_id, table_id, table_no, source, status, "
                        + "guest_count, total_amount, discount_amount, pay_amount, remark, idempotent_key, "
                        + "created_at, updated_at, settled_at, deleted) "
                        + "VALUES (?, ?, ?, ?, 2, ?, 1, ?, ?, ?, '', ?, DATE_SUB(NOW(), INTERVAL 30 MINUTE), NOW(), "
                        + (settled ? "NOW()" : "NULL") + ", 0)",
                orderNo, ownerStoreId, tableId, tableNo, status, new BigDecimal(total),
                new BigDecimal(discount), new BigDecimal(pay), "p13-" + orderNo);
        return jdbcTemplate.queryForObject("SELECT id FROM biz_order WHERE order_no = ?", Long.class, orderNo);
    }

    private void addItem(long orderId, String orderNo, String dishName, String skuName,
                         String price, int quantity, int status) {
        BigDecimal unit = new BigDecimal(price);
        BigDecimal amount = unit.multiply(BigDecimal.valueOf(quantity)).setScale(2, java.math.RoundingMode.HALF_UP);
        Long ownerStoreId = jdbcTemplate.queryForObject("SELECT store_id FROM biz_order WHERE id = ?",
                Long.class, orderId);
        jdbcTemplate.update("INSERT INTO order_item (store_id, order_id, order_no, dish_id, dish_name, sku_id, "
                        + "sku_name, price, quantity, amount, remark, status, created_at, updated_at, deleted) "
                        + "VALUES (?, ?, ?, 0, ?, 0, ?, ?, ?, ?, '', ?, NOW(), NOW(), 0)",
                ownerStoreId, orderId, orderNo, dishName, skuName, unit, quantity, amount, status);
    }

    private void seedPayment(long orderId, String orderNo, int method, int status, String amount, long operatorId) {
        String payNo = "P13" + System.nanoTime() + SEQ.incrementAndGet();
        Long ownerStoreId = jdbcTemplate.queryForObject("SELECT store_id FROM biz_order WHERE id = ?",
                Long.class, orderId);
        jdbcTemplate.update("INSERT INTO payment_record (pay_no, store_id, order_id, order_no, method, amount, "
                        + "status, operator_id, paid_at, created_at, updated_at, deleted) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), NOW(), 0)",
                payNo, ownerStoreId, orderId, orderNo, method, new BigDecimal(amount), status, operatorId,
                status == 1 ? java.sql.Timestamp.valueOf(java.time.LocalDateTime.now()) : null);
    }

    private long seedMember(long ownerStoreId, String phone, String name, String balance, int status) {
        jdbcTemplate.update("INSERT INTO member (store_id, phone, name, balance, total_recharge, total_pay, status, "
                        + "deleted) VALUES (?, ?, ?, ?, 0.00, 0.00, ?, 0)",
                ownerStoreId, phone, name, new BigDecimal(balance), status);
        return jdbcTemplate.queryForObject("SELECT id FROM member WHERE store_id = ? AND phone = ?", Long.class,
                ownerStoreId, phone);
    }

    private void seedMemberTx(long ownerStoreId, long memberId, int type, String amount, String balanceAfter,
                              long orderId, String orderNo) {
        jdbcTemplate.update("INSERT INTO member_transaction (store_id, member_id, type, amount, balance_after, "
                        + "order_id, order_no, refund_no, operator_id, operator_name, remark, created_at, updated_at, "
                        + "deleted) VALUES (?, ?, ?, ?, ?, ?, ?, '', 0, 'I25 收银员', '', NOW(), NOW(), 0)",
                ownerStoreId, memberId, type, new BigDecimal(amount), new BigDecimal(balanceAfter), orderId, orderNo);
    }

    private Credential tokenFor(long ownerStoreId, String role, String templateUsername, String password,
                                String realName) throws Exception {
        String username = "p13_" + ownerStoreId + "_" + role.toLowerCase() + "_" + (System.nanoTime() % 1000);
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                        + "status, deleted) SELECT ?, password, ?, '', ?, ?, 1, 0 FROM sys_user WHERE username = ?",
                username, realName, role, ownerStoreId, templateUsername);
        Long userId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        createdUsers.add(userId);
        return new Credential(userId, username, login(username, password));
    }

    private String hqToken() throws Exception {
        String username = "p13_hq_" + (System.nanoTime() % 1000);
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                + "status, deleted) SELECT ?, password, 'I13 总部', '', 'HQ_ADMIN', 0, 1, 0 "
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

    private org.springframework.mock.web.MockHttpServletResponse receipt(long orderId, String token,
                                                                         Long headerStore, String paramStore)
            throws Exception {
        MockHttpServletRequestBuilder request = get("/api/pos/order/" + orderId + "/receipt");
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

    private org.springframework.mock.web.MockHttpServletResponse log(long orderId, String token, String result,
                                                                     Long headerStore, String paramStore)
            throws Exception {
        return submitJson("/api/pos/order/" + orderId + "/receipt/log", token,
                objectMapper.writeValueAsString(Map.of("result", result)), headerStore, paramStore);
    }

    private org.springframework.mock.web.MockHttpServletResponse submitJson(String path, String token,
                                                                            String payload,
                                                                            Long headerStore, String paramStore)
            throws Exception {
        MockHttpServletRequestBuilder request = post(path);
        if (token != null) {
            request = request.header("Authorization", "Bearer " + token);
        }
        if (payload != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(payload);
        }
        if (headerStore != null) {
            request = request.header("X-Store-Id", String.valueOf(headerStore));
        }
        if (paramStore != null) {
            request = request.param("storeId", paramStore);
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private JsonNode body(org.springframework.mock.web.MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode body(String content) throws Exception {
        return objectMapper.readTree(content);
    }

    private Map<String, Object> latestLog(long orderId) {
        return jdbcTemplate.queryForMap("SELECT * FROM operation_log WHERE object_type = 'biz_order' "
                + "AND object_id = ? AND action IN ('打印小票','重打小票') ORDER BY id DESC LIMIT 1", orderId);
    }

    private int countLogs(long orderId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM operation_log WHERE object_type = 'biz_order' "
                + "AND object_id = ? AND action IN ('打印小票','重打小票')", Integer.class, orderId);
    }

    private int paymentCount(long orderId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM payment_record WHERE order_id = ?",
                Integer.class, orderId);
    }

    private BigDecimal paidAmount(long orderId) {
        return jdbcTemplate.queryForObject("SELECT amount FROM payment_record WHERE order_id = ? AND status = 1",
                BigDecimal.class, orderId);
    }

    private int orderStatus(long orderId) {
        return jdbcTemplate.queryForObject("SELECT status FROM biz_order WHERE id = ?", Integer.class, orderId);
    }

    private int tableStatus(long tableId) {
        return jdbcTemplate.queryForObject("SELECT status FROM dining_table WHERE id = ?", Integer.class, tableId);
    }

    private record Credential(long id, String username, String token) {
    }
}