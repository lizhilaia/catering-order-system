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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * I-14 退款与整单取消契约测试。
 *
 * <p>覆盖：阈值内直通、超金额/超比例/跨日待审核且订单冻结、审核通过回补（DB + Redis、幂等）、
 * 驳回原因、单品分摊（三行舍入 + 兜底）、已退明细不可重复退、待审核互斥、已退款不可结算、
 * 取消 0→4 与桌台 2→1（ORDER_CANCEL 推送）、权限与门店口径、退款不改支付记录。
 * 只写测试库 {@code catering_order_test_iso}（REDIS_DB=1），{@code @AfterEach} 精确清理。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PosRefundTest {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");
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

    private long storeId;
    private String cashierToken;
    private String managerToken;
    private String hqToken;
    private long cashierId;
    private final List<Long> createdStores = new ArrayList<>();
    private final List<Long> createdUsers = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        String code = "S14" + (System.nanoTime() % 100_000);
        storeId = seedStore(code, "I-14 退款测试店");
        Credential cashier = tokenFor("CASHIER", "cashier01", "Cashier@123", "I14 收银员");
        cashierToken = cashier.token();
        cashierId = cashier.id();
        managerToken = tokenFor("MANAGER", "manager01", "Store@123", "I14 店长").token();
        hqToken = hqToken();
    }

    @AfterEach
    void tearDown() {
        for (Long store : createdStores) {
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
        for (Long user : createdUsers) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", user);
        }
        createdStores.clear();
        createdUsers.clear();
    }

    // ---------------------------------------------------------------- 阈值与直通

    @Test
    @DisplayName("收银员单品退款在阈值内（10 元 / 10%）：直接通过、订单仍 3、明细 3、库存 DB+Redis 回补、支付记录不变")
    void itemRefundWithinThresholdExecutesAndRestoresStock() throws Exception {
        String orderNo = orderNo();
        long tableId = seedTable("R14A01", 4);
        long skuId = seedSku("标准", "10.00", 10);
        long orderId = seedOrder(tableId, orderNo, 3, "100.00", "0.00", "100.00", true);
        long itemId = addItem(orderId, orderNo, "小菜", "标准", "10.00", 1, 2, skuId);
        long otherId = addItem(orderId, orderNo, "大菜", "", "90.00", 1, 2, 0);
        seedPayment(orderId, 3, 1, "100.00", cashierId);
        redis.opsForValue().set(stockKey(skuId), "8");

        JsonNode data = okRefund(orderNo, orderId, 2, List.of(itemId), "菜做错了", cashierToken, null, null);
        assertThat(data.get("auditStatus").asInt()).isEqualTo(1);
        assertThat(new BigDecimal(data.get("amount").asText())).isEqualByComparingTo("10.00");
        assertThat(itemAmountSum(data)).isEqualByComparingTo("10.00");

        assertThat(orderStatus(orderId)).isEqualTo(3);
        assertThat(itemStatus(itemId)).isEqualTo(3);
        assertThat(itemStatus(otherId)).isEqualTo(2);
        assertThat(dbStock(skuId)).isEqualTo(11);
        assertThat(redisStock(skuId)).isEqualTo(9);
        assertThat(paymentCount(orderId)).isEqualTo(1);
        assertThat(paidStatus(orderId)).isEqualTo(1);
        assertThat(paidAmount(orderId)).isEqualByComparingTo("100.00");
        // 单品未退完：订单仍 3，推同状态内容变更信号
        verify(pushService).pushOrderStatusAfterCommit(storeId, orderNo, 3, 3);
        assertThat(latestLog(orderId).get("action")).isEqualTo("退款申请");
        assertThat(refundItemCount(orderId)).isEqualTo(1);
    }

    @Test
    @DisplayName("收银员超金额（>50 元）待审核：订单仍 3、明细未退、库存不动、无推送")
    void overAmountGoesPendingAndFreezesOrder() throws Exception {
        String orderNo = orderNo();
        long tableId = seedTable("R14A02", 4);
        long skuId = seedSku("标准", "10.00", 10);
        long orderId = seedOrder(tableId, orderNo, 3, "60.00", "0.00", "60.00", true);
        long itemId = addItem(orderId, orderNo, "测试菜", "标准", "30.00", 2, 2, skuId);
        seedPayment(orderId, 3, 1, "60.00", cashierId);
        redis.opsForValue().set(stockKey(skuId), "8");

        JsonNode data = okRefund(orderNo, orderId, 1, null, "整单退", cashierToken, null, null);
        assertThat(data.get("auditStatus").asInt()).isEqualTo(0);
        assertThat(orderStatus(orderId)).isEqualTo(3);
        assertThat(itemStatus(itemId)).isEqualTo(2);
        assertThat(dbStock(skuId)).isEqualTo(10);
        assertThat(redisStock(skuId)).isEqualTo(8);
        verifyNoInteractions(pushService);
        assertThat(pendingCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("收银员超比例（40% > 30%）待审核")
    void overRatioGoesPending() throws Exception {
        String orderNo = orderNo();
        long tableId = seedTable("R14A03", 4);
        long orderId = seedOrder(tableId, orderNo, 3, "50.00", "0.00", "50.00", true);
        long itemId = addItem(orderId, orderNo, "A 菜", "", "20.00", 1, 2, 0);
        addItem(orderId, orderNo, "B 菜", "", "30.00", 1, 2, 0);
        seedPayment(orderId, 3, 1, "50.00", cashierId);

        JsonNode data = okRefund(orderNo, orderId, 2, List.of(itemId), "退 A", cashierToken, null, null);
        assertThat(data.get("auditStatus").asInt()).isEqualTo(0);
        assertThat(new BigDecimal(data.get("amount").asText())).isEqualByComparingTo("20.00");
        assertThat(orderStatus(orderId)).isEqualTo(3);
        assertThat(itemStatus(itemId)).isEqualTo(2);
    }

    @Test
    @DisplayName("跨日订单（settled_at 昨天）小额也待审核")
    void crossDayGoesPending() throws Exception {
        String orderNo = orderNo();
        long tableId = seedTable("R14A04", 4);
        long orderId = seedOrder(tableId, orderNo, 3, "10.00", "0.00", "10.00", true);
        addItem(orderId, orderNo, "小菜", "", "10.00", 1, 2, 0);
        seedPayment(orderId, 3, 1, "10.00", cashierId);
        jdbcTemplate.update("UPDATE biz_order SET settled_at = DATE_SUB(NOW(), INTERVAL 1 DAY) WHERE id = ?", orderId);

        JsonNode data = okRefund(orderNo, orderId, 1, null, "隔天退", cashierToken, null, null);
        assertThat(data.get("auditStatus").asInt()).isEqualTo(0);
        assertThat(orderStatus(orderId)).isEqualTo(3);
    }

    // ---------------------------------------------------------------- 审核

    @Test
    @DisplayName("店长审核通过：退款单 1、订单 5、库存回补、Σrefund_item = 退款额")
    void approveRestoresStockAndClosesOrder() throws Exception {
        String orderNo = orderNo();
        long tableId = seedTable("R14B01", 4);
        long skuId = seedSku("标准", "10.00", 10);
        long orderId = seedOrder(tableId, orderNo, 3, "60.00", "0.00", "60.00", true);
        long itemId = addItem(orderId, orderNo, "测试菜", "标准", "30.00", 2, 2, skuId);
        seedPayment(orderId, 3, 1, "60.00", cashierId);
        redis.opsForValue().set(stockKey(skuId), "8");
        JsonNode applied = okRefund(orderNo, orderId, 1, null, "整单退", cashierToken, null, null);
        long refundId = applied.get("id").asLong();

        JsonNode approved = okApprove(refundId, managerToken);
        assertThat(approved.get("auditStatus").asInt()).isEqualTo(1);
        assertThat(orderStatus(orderId)).isEqualTo(5);
        assertThat(itemStatus(itemId)).isEqualTo(3);
        assertThat(dbStock(skuId)).isEqualTo(12);
        assertThat(redisStock(skuId)).isEqualTo(10);
        assertThat(refundItemSum(refundId)).isEqualByComparingTo("60.00");
        verify(pushService).pushOrderStatusAfterCommit(storeId, orderNo, 3, 5);
        assertThat(refundLogCount(orderId)).isGreaterThanOrEqualTo(1);
    }

    @Test
    @DisplayName("重复审核 4004 且库存只回补一次")
    void approveTwiceRejectedAndRestoredOnce() throws Exception {
        String orderNo = orderNo();
        long tableId = seedTable("R14B02", 4);
        long skuId = seedSku("标准", "10.00", 10);
        long orderId = seedOrder(tableId, orderNo, 3, "60.00", "0.00", "60.00", true);
        addItem(orderId, orderNo, "测试菜", "标准", "30.00", 2, 2, skuId);
        seedPayment(orderId, 3, 1, "60.00", cashierId);
        JsonNode applied = okRefund(orderNo, orderId, 1, null, "整单退", cashierToken, null, null);
        long refundId = applied.get("id").asLong();
        okApprove(refundId, managerToken);
        int stockAfterFirst = dbStock(skuId);

        var second = approve(refundId, managerToken);
        assertThat(second.getStatus()).isEqualTo(400);
        JsonNode body = body(second);
        assertThat(body.get("code").asInt()).isEqualTo(4004);
        assertThat(body.get("message").asText()).contains("退款单当前为「已通过」，不允许审核");
        assertThat(dbStock(skuId)).isEqualTo(stockAfterFirst);
    }

    @Test
    @DisplayName("审核驳回：audit=2、写 audit_remark、订单仍 3、库存不动、日志含驳回原因")
    void rejectWritesRemarkAndKeepsOrder() throws Exception {
        String orderNo = orderNo();
        long tableId = seedTable("R14B03", 4);
        long skuId = seedSku("标准", "10.00", 10);
        long orderId = seedOrder(tableId, orderNo, 3, "60.00", "0.00", "60.00", true);
        addItem(orderId, orderNo, "测试菜", "标准", "30.00", 2, 2, skuId);
        seedPayment(orderId, 3, 1, "60.00", cashierId);
        JsonNode applied = okRefund(orderNo, orderId, 1, null, "整单退", cashierToken, null, null);
        long refundId = applied.get("id").asLong();

        JsonNode rejected = okReject(refundId, "顾客已离店，需重新确认", managerToken);
        assertThat(rejected.get("auditStatus").asInt()).isEqualTo(2);
        assertThat(rejected.get("auditRemark").asText()).contains("顾客已离店");
        assertThat(orderStatus(orderId)).isEqualTo(3);
        assertThat(dbStock(skuId)).isEqualTo(10);
        Map<String, Object> log = latestLog(orderId);
        assertThat(log.get("action")).isEqualTo("退款审核驳回");
        assertThat(String.valueOf(log.get("detail"))).contains("顾客已离店");
    }

    // ---------------------------------------------------------------- 单品分摊

    @Test
    @DisplayName("单品退款按折前金额分摊整单优惠：33.33 × 81 / 100 = 27.00，订单仍 3")
    void itemRefundAllocatesWholeDiscount() throws Exception {
        String orderNo = orderNo();
        long tableId = seedTable("R14C01", 4);
        long orderId = seedOrder(tableId, orderNo, 3, "100.00", "19.00", "81.00", true);
        long itemId = addItem(orderId, orderNo, "A 菜", "", "33.33", 1, 2, 0);
        addItem(orderId, orderNo, "B 菜", "", "33.33", 1, 2, 0);
        addItem(orderId, orderNo, "C 菜", "", "33.34", 1, 2, 0);
        seedPayment(orderId, 3, 1, "81.00", cashierId);

        JsonNode data = okRefund(orderNo, orderId, 2, List.of(itemId), "退 A", managerToken, null, null);
        assertThat(data.get("auditStatus").asInt()).isEqualTo(1);
        assertThat(new BigDecimal(data.get("amount").asText())).isEqualByComparingTo("27.00");
        assertThat(orderStatus(orderId)).isEqualTo(3);
        assertThat(itemStatus(itemId)).isEqualTo(3);
        assertThat(refundItemSum(data.get("id").asLong())).isEqualByComparingTo("27.00");
    }

    @Test
    @DisplayName("三行依次退完：两次公式 + 末次兜底，Σ = pay_amount，订单 3→5")
    void threeLineRoundingSumsToPayAndClosesOrder() throws Exception {
        String orderNo = orderNo();
        long tableId = seedTable("R14C02", 4);
        long orderId = seedOrder(tableId, orderNo, 3, "100.00", "19.00", "81.00", true);
        long a = addItem(orderId, orderNo, "A 菜", "", "33.33", 1, 2, 0);
        long b = addItem(orderId, orderNo, "B 菜", "", "33.33", 1, 2, 0);
        long c = addItem(orderId, orderNo, "C 菜", "", "33.34", 1, 2, 0);
        seedPayment(orderId, 3, 1, "81.00", cashierId);

        JsonNode first = okRefund(orderNo, orderId, 2, List.of(a), "退 A", managerToken, null, null);
        JsonNode second = okRefund(orderNo, orderId, 2, List.of(b), "退 B", managerToken, null, null);
        JsonNode third = okRefund(orderNo, orderId, 2, List.of(c), "退 C", managerToken, null, null);
        BigDecimal sum = new BigDecimal(first.get("amount").asText())
                .add(new BigDecimal(second.get("amount").asText()))
                .add(new BigDecimal(third.get("amount").asText()));
        assertThat(sum).isEqualByComparingTo("81.00");
        assertThat(orderStatus(orderId)).isEqualTo(5);
        assertThat(totalRefundItemAmount(orderId)).isEqualByComparingTo("81.00");
        assertThat(totalRefundAmount(orderId)).isEqualByComparingTo("81.00");
        assertThat(paymentCount(orderId)).isEqualTo(1);
    }

    @Test
    @DisplayName("已退明细不可重复退：4004「该明细当前为「已退」」")
    void refundedItemCannotRefundAgain() throws Exception {
        String orderNo = orderNo();
        long tableId = seedTable("R14C03", 4);
        long orderId = seedOrder(tableId, orderNo, 3, "100.00", "19.00", "81.00", true);
        long a = addItem(orderId, orderNo, "A 菜", "", "33.33", 1, 2, 0);
        addItem(orderId, orderNo, "B 菜", "", "66.67", 1, 2, 0);
        seedPayment(orderId, 3, 1, "81.00", cashierId);
        okRefund(orderNo, orderId, 2, List.of(a), "退 A", managerToken, null, null);

        var again = refund(orderId, 2, List.of(a), "再退 A", managerToken, null, null);
        assertThat(again.getStatus()).isEqualTo(400);
        JsonNode body = body(again);
        assertThat(body.get("code").asInt()).isEqualTo(4004);
        assertThat(body.get("message").asText()).contains("该明细当前为「已退」，不允许退款");
    }

    @Test
    @DisplayName("同一订单已有待审核退款单：第二条申请 4004")
    void pendingMutexBlocksSecondApplication() throws Exception {
        String orderNo = orderNo();
        long tableId = seedTable("R14C04", 4);
        long orderId = seedOrder(tableId, orderNo, 3, "60.00", "0.00", "60.00", true);
        addItem(orderId, orderNo, "A 菜", "", "30.00", 1, 2, 0);
        addItem(orderId, orderNo, "B 菜", "", "30.00", 1, 2, 0);
        seedPayment(orderId, 3, 1, "60.00", cashierId);
        okRefund(orderNo, orderId, 1, null, "整单退", cashierToken, null, null);

        var second = refund(orderId, 1, null, "再申请", cashierToken, null, null);
        assertThat(second.getStatus()).isEqualTo(400);
        assertThat(body(second).get("code").asInt()).isEqualTo(4004);
        assertThat(pendingCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("已退款订单不可再结算：4004「订单当前为「已退款」，不允许结算」")
    void refundedOrderCannotSettle() throws Exception {
        String orderNo = orderNo();
        long tableId = seedTable("R14C05", 4);
        long orderId = seedOrder(tableId, orderNo, 3, "30.00", "0.00", "30.00", true);
        addItem(orderId, orderNo, "A 菜", "", "30.00", 1, 2, 0);
        seedPayment(orderId, 3, 1, "30.00", cashierId);
        okRefund(orderNo, orderId, 1, null, "整单退", managerToken, null, null);
        assertThat(orderStatus(orderId)).isEqualTo(5);

        var settle = submitJson("/api/pos/order/" + orderId + "/settle", managerToken,
                objectMapper.writeValueAsString(Map.of("method", 3)), null, null);
        assertThat(settle.getStatus()).isEqualTo(400);
        JsonNode body = body(settle);
        assertThat(body.get("code").asInt()).isEqualTo(4004);
        assertThat(body.get("message").asText()).contains("订单当前为「已退款」，不允许结算");
    }

    // ---------------------------------------------------------------- 取消

    @Test
    @DisplayName("整单取消 0→4：明细 3、库存回补、桌台 2→1、推 ORDER_CANCEL + TABLE_STATUS(1)")
    void cancelPendingOrderBacksTableAndPushes() throws Exception {
        String orderNo = orderNo();
        long tableId = seedTable("R14D01", 2);
        long skuId = seedSku("标准", "10.00", 10);
        long orderId = seedOrder(tableId, orderNo, 0, "20.00", "0.00", "20.00", false);
        long itemId = addItem(orderId, orderNo, "测试菜", "标准", "10.00", 2, 0, skuId);
        redis.opsForValue().set(stockKey(skuId), "8");

        var response = cancel(orderId, "顾客取消", cashierToken, null, null);
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(orderStatus(orderId)).isEqualTo(4);
        assertThat(itemStatus(itemId)).isEqualTo(3);
        assertThat(dbStock(skuId)).isEqualTo(12);
        assertThat(redisStock(skuId)).isEqualTo(10);
        assertThat(tableStatus(tableId)).isEqualTo(1);
        verify(pushService).pushOrderCancelAfterCommit(storeId, orderNo, "顾客取消");
        verify(pushService).pushTableStatusAfterCommit(storeId, tableId, 1);
        assertThat(latestLog(orderId).get("action")).isEqualTo("取消订单");
    }

    @Test
    @DisplayName("非 0 状态取消：4004「订单当前为「制作中」，不允许取消」")
    void cancelNonPendingRejected() throws Exception {
        String orderNo = orderNo();
        long tableId = seedTable("R14D02", 2);
        long orderId = seedOrder(tableId, orderNo, 1, "10.00", "0.00", "10.00", false);
        addItem(orderId, orderNo, "测试菜", "", "10.00", 1, 1, 0);

        var response = cancel(orderId, "取消", cashierToken, null, null);
        assertThat(response.getStatus()).isEqualTo(400);
        JsonNode body = body(response);
        assertThat(body.get("code").asInt()).isEqualTo(4004);
        assertThat(body.get("message").asText()).contains("订单当前为「制作中」，不允许取消");
        assertThat(orderStatus(orderId)).isEqualTo(1);
    }

    // ---------------------------------------------------------------- 权限与门店

    @Test
    @DisplayName("权限与门店：401 / 收银员审核 403 / 总部 403 / storeId 参数与头 4001 / 总部+storeId 4001 / 他店 403 / 404")
    void permissionsAndStoreScope() throws Exception {
        String orderNo = orderNo();
        long tableId = seedTable("R14E01", 4);
        long orderId = seedOrder(tableId, orderNo, 3, "10.00", "0.00", "10.00", true);
        addItem(orderId, orderNo, "A 菜", "", "10.00", 1, 2, 0);
        seedPayment(orderId, 3, 1, "10.00", cashierId);
        JsonNode applied = okRefund(orderNo, orderId, 1, null, "整单退", cashierToken, null, null);
        long refundId = applied.get("id").asLong();

        // 401
        var anonymous = refund(orderId, 1, null, "退", null, null, null);
        assertThat(anonymous.getStatus()).isEqualTo(401);
        // 收银员审核 403
        var cashierApprove = approve(refundId, cashierToken);
        assertThat(cashierApprove.getStatus()).isEqualTo(403);
        // 收银员看待审核列表 403
        var cashierPending = getJson("/api/pos/refund/pending", cashierToken);
        assertThat(cashierPending.getStatus()).isEqualTo(403);
        // 总部申请 403
        var hqRefund = refund(orderId, 1, null, "退", hqToken, null, null);
        assertThat(hqRefund.getStatus()).isEqualTo(403);
        // 总部 + storeId → 4001（门店参数先于总部 403）
        var hqStore = refund(orderId, 1, null, "退", hqToken, null, String.valueOf(storeId));
        assertThat(hqStore.getStatus()).isEqualTo(400);
        assertThat(body(hqStore).get("code").asInt()).isEqualTo(4001);
        // 本店令牌 + storeId 参数 / 头 → 4001
        var param = refund(orderId, 1, null, "退", cashierToken, null, String.valueOf(storeId));
        assertThat(body(param).get("code").asInt()).isEqualTo(4001);
        var header = refund(orderId, 1, null, "退", cashierToken, storeId, null);
        assertThat(body(header).get("code").asInt()).isEqualTo(4001);
        // 他店订单 403
        long otherStore = seedStore("S14X" + (System.nanoTime() % 100_000), "I-14 他店");
        long otherTable = seedTable(otherStore, "X14A01", 4);
        long otherOrder = seedOrder(otherTable, orderNo() + "X", 3, "5.00", "0.00", "5.00", true);
        var cross = refund(otherOrder, 1, null, "退", cashierToken, null, null);
        assertThat(cross.getStatus()).isEqualTo(403);
        // 404
        var missing = refund(999_999_999L, 1, null, "退", cashierToken, null, null);
        assertThat(missing.getStatus()).isEqualTo(404);
    }

    @Test
    @DisplayName("退款不改支付记录：数量、金额、状态、支付时间都不变")
    void refundDoesNotTouchPaymentRecord() throws Exception {
        String orderNo = orderNo();
        long tableId = seedTable("R14E02", 4);
        long orderId = seedOrder(tableId, orderNo, 3, "30.00", "0.00", "30.00", true);
        addItem(orderId, orderNo, "A 菜", "", "30.00", 1, 2, 0);
        seedPayment(orderId, 3, 1, "30.00", cashierId);
        Map<String, Object> before = jdbcTemplate.queryForMap(
                "SELECT id, pay_no, method, amount, status, paid_at FROM payment_record WHERE order_id = ?", orderId);

        okRefund(orderNo, orderId, 1, null, "整单退", managerToken, null, null);

        Map<String, Object> after = jdbcTemplate.queryForMap(
                "SELECT id, pay_no, method, amount, status, paid_at FROM payment_record WHERE order_id = ?", orderId);
        assertThat(after.get("id")).isEqualTo(before.get("id"));
        assertThat(after.get("pay_no")).isEqualTo(before.get("pay_no"));
        assertThat(after.get("method")).isEqualTo(before.get("method"));
        assertThat(String.valueOf(after.get("amount"))).isEqualTo(String.valueOf(before.get("amount")));
        assertThat(after.get("status")).isEqualTo(1);
        assertThat(after.get("paid_at")).isEqualTo(before.get("paid_at"));
    }

    // ---------------------------------------------------------------- helper

    private JsonNode okRefund(String orderNo, long orderId, int type, List<Long> items, String reason,
                              String token, Long headerStore, String paramStore) throws Exception {
        var response = refund(orderId, type, items, reason, token, headerStore, paramStore);
        JsonNode body = body(response);
        assertThat(response.getStatus()).as("退款申请应成功: %s", body).isEqualTo(200);
        assertThat(body.get("code").asInt()).isZero();
        return body.get("data");
    }

    private org.springframework.mock.web.MockHttpServletResponse refund(long orderId, int type, List<Long> items,
                                                                       String reason, String token,
                                                                       Long headerStore, String paramStore)
            throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderId", orderId);
        payload.put("refundType", type);
        if (items != null) {
            payload.put("itemIds", items);
        }
        payload.put("reason", reason);
        return submitJson("/api/pos/order/refund", token, objectMapper.writeValueAsString(payload),
                headerStore, paramStore);
    }

    private JsonNode okApprove(long refundId, String token) throws Exception {
        var response = approve(refundId, token);
        assertThat(response.getStatus()).isEqualTo(200);
        return body(response).get("data");
    }

    private org.springframework.mock.web.MockHttpServletResponse approve(long refundId, String token) throws Exception {
        return submitJson("/api/pos/refund/" + refundId + "/approve", token, null, null, null);
    }

    private JsonNode okReject(long refundId, String reason, String token) throws Exception {
        var response = submitJson("/api/pos/refund/" + refundId + "/reject", token,
                objectMapper.writeValueAsString(Map.of("reason", reason)), null, null);
        assertThat(response.getStatus()).isEqualTo(200);
        return body(response).get("data");
    }

    private org.springframework.mock.web.MockHttpServletResponse cancel(long orderId, String reason, String token,
                                                                       Long headerStore, String paramStore)
            throws Exception {
        return submitJson("/api/pos/order/cancel", token,
                objectMapper.writeValueAsString(Map.of("orderId", orderId, "reason", reason)),
                headerStore, paramStore);
    }

    private org.springframework.mock.web.MockHttpServletResponse getJson(String path, String token) throws Exception {
        MockHttpServletRequestBuilder request = get(path);
        if (token != null) {
            request = request.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private org.springframework.mock.web.MockHttpServletResponse submitJson(String path, String token, String payload,
                                                                           Long headerStore, String paramStore)
            throws Exception {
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

    private JsonNode body(org.springframework.mock.web.MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private String orderNo() {
        return "S14" + LocalDate.now().format(DAY) + String.format("%04d", SEQ.incrementAndGet());
    }

    private long seedStore(String code, String name) {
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
                + "VALUES (?, ?, 'I-14 退款区', ?, 4, 0)", ownerStoreId, tableNo, status);
        return jdbcTemplate.queryForObject("SELECT id FROM dining_table WHERE store_id = ? AND table_no = ? "
                + "AND deleted = 0", Long.class, ownerStoreId, tableNo);
    }

    private long seedSku(String skuName, String priceExtra, int stock) {
        String dishName = "I14菜" + SEQ.incrementAndGet();
        jdbcTemplate.update("INSERT INTO dish (store_id, category_id, dish_name, image_url, price, unit, description, "
                + "status, sort_no, deleted) VALUES (?, 0, ?, '', 10.00, '份', '', 1, 0, 0)", storeId, dishName);
        Long dishId = jdbcTemplate.queryForObject(
                "SELECT id FROM dish WHERE store_id = ? ORDER BY id DESC LIMIT 1", Long.class, storeId);
        jdbcTemplate.update("INSERT INTO dish_sku (store_id, dish_id, sku_name, price_extra, stock, status, sort_no, "
                + "deleted) VALUES (?, ?, ?, ?, ?, 1, 0, 0)", storeId, dishId, skuName,
                new BigDecimal(priceExtra), stock);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM dish_sku WHERE store_id = ? ORDER BY id DESC LIMIT 1", Long.class, storeId);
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
                new BigDecimal(discount), new BigDecimal(pay), "p14-" + orderNo);
        return jdbcTemplate.queryForObject("SELECT id FROM biz_order WHERE order_no = ?", Long.class, orderNo);
    }

    private long addItem(long orderId, String orderNo, String dishName, String skuName,
                         String price, int quantity, int status, long skuId) {
        BigDecimal unit = new BigDecimal(price);
        BigDecimal amount = unit.multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.HALF_UP);
        Long ownerStoreId = jdbcTemplate.queryForObject("SELECT store_id FROM biz_order WHERE id = ?",
                Long.class, orderId);
        jdbcTemplate.update("INSERT INTO order_item (store_id, order_id, order_no, dish_id, dish_name, sku_id, "
                        + "sku_name, price, quantity, amount, remark, status, created_at, updated_at, deleted) "
                        + "VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, '', ?, NOW(), NOW(), 0)",
                ownerStoreId, orderId, orderNo, dishName, skuId, skuName, unit, quantity, amount, status);
        return jdbcTemplate.queryForObject("SELECT id FROM order_item WHERE order_id = ? ORDER BY id DESC LIMIT 1",
                Long.class, orderId);
    }

    private void seedPayment(long orderId, int method, int status, String amount, long operatorId) {
        String payNo = "P14" + System.nanoTime() + SEQ.incrementAndGet();
        Long ownerStoreId = jdbcTemplate.queryForObject("SELECT store_id FROM biz_order WHERE id = ?",
                Long.class, orderId);
        String orderNo = jdbcTemplate.queryForObject("SELECT order_no FROM biz_order WHERE id = ?",
                String.class, orderId);
        jdbcTemplate.update("INSERT INTO payment_record (pay_no, store_id, order_id, order_no, method, amount, "
                        + "status, operator_id, paid_at, created_at, updated_at, deleted) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), NOW(), 0)",
                payNo, ownerStoreId, orderId, orderNo, method, new BigDecimal(amount), status, operatorId,
                status == 1 ? java.sql.Timestamp.valueOf(java.time.LocalDateTime.now()) : null);
    }

    private Credential tokenFor(String role, String templateUsername, String password, String realName)
            throws Exception {
        String username = "p14_" + role.toLowerCase() + "_" + (System.nanoTime() % 100000);
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                        + "status, deleted) SELECT ?, password, ?, '', ?, ?, 1, 0 FROM sys_user WHERE username = ?",
                username, realName, role, storeId, templateUsername);
        Long userId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        createdUsers.add(userId);
        return new Credential(userId, login(username, password));
    }

    private String hqToken() throws Exception {
        String username = "p14_hq_" + (System.nanoTime() % 100000);
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                + "status, deleted) SELECT ?, password, 'I14 总部', '', 'HQ_ADMIN', 0, 1, 0 "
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

    private Map<String, Object> latestLog(long orderId) {
        return jdbcTemplate.queryForMap("SELECT * FROM operation_log WHERE object_type = 'biz_order' "
                + "AND object_id = ? ORDER BY id DESC LIMIT 1", orderId);
    }

    private int refundLogCount(long orderId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM operation_log WHERE object_type = 'biz_order' "
                + "AND object_id = ? AND action IN ('退款申请','退款审核通过')", Integer.class, orderId);
    }

    private int orderStatus(long orderId) {
        return jdbcTemplate.queryForObject("SELECT status FROM biz_order WHERE id = ?", Integer.class, orderId);
    }

    private int itemStatus(long itemId) {
        return jdbcTemplate.queryForObject("SELECT status FROM order_item WHERE id = ?", Integer.class, itemId);
    }

    private int tableStatus(long tableId) {
        return jdbcTemplate.queryForObject("SELECT status FROM dining_table WHERE id = ?", Integer.class, tableId);
    }

    private int dbStock(long skuId) {
        return jdbcTemplate.queryForObject("SELECT stock FROM dish_sku WHERE id = ?", Integer.class, skuId);
    }

    private String stockKey(long skuId) {
        return "catering:stock:" + storeId + ":" + skuId;
    }

    private int redisStock(long skuId) {
        String value = redis.opsForValue().get(stockKey(skuId));
        return value == null ? -1 : Integer.parseInt(value);
    }

    private int paymentCount(long orderId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM payment_record WHERE order_id = ?",
                Integer.class, orderId);
    }

    private Integer paidStatus(long orderId) {
        return jdbcTemplate.queryForObject("SELECT status FROM payment_record WHERE order_id = ? "
                + "AND status = 1 ORDER BY id DESC LIMIT 1", Integer.class, orderId);
    }

    private BigDecimal paidAmount(long orderId) {
        return jdbcTemplate.queryForObject("SELECT amount FROM payment_record WHERE order_id = ? "
                + "AND status = 1 ORDER BY id DESC LIMIT 1", BigDecimal.class, orderId);
    }

    private int pendingCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM refund_record WHERE store_id = ? "
                + "AND audit_status = 0", Integer.class, storeId);
    }

    private int refundItemCount(long orderId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM refund_item ri JOIN refund_record rr "
                + "ON rr.id = ri.refund_id WHERE rr.order_id = ?", Integer.class, orderId);
    }

    private BigDecimal refundItemSum(long refundId) {
        return jdbcTemplate.queryForObject("SELECT COALESCE(SUM(amount),0) FROM refund_item WHERE refund_id = ?",
                BigDecimal.class, refundId);
    }

    private BigDecimal totalRefundItemAmount(long orderId) {
        return jdbcTemplate.queryForObject("SELECT COALESCE(SUM(ri.amount),0) FROM refund_item ri "
                + "JOIN refund_record rr ON rr.id = ri.refund_id WHERE rr.order_id = ?", BigDecimal.class, orderId);
    }

    private BigDecimal totalRefundAmount(long orderId) {
        return jdbcTemplate.queryForObject("SELECT COALESCE(SUM(amount),0) FROM refund_record WHERE order_id = ? "
                + "AND audit_status = 1", BigDecimal.class, orderId);
    }

    private BigDecimal itemAmountSum(JsonNode refund) {
        BigDecimal sum = BigDecimal.ZERO;
        for (JsonNode item : refund.get("items")) {
            sum = sum.add(new BigDecimal(item.get("amount").asText()));
        }
        return sum;
    }

    private record Credential(long id, String token) {
    }
}