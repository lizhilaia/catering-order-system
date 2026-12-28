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
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 会员后台管理契约测试（I-24）：开卡 / 模拟充值 / 停用启用 / 列表 / 余额流水 / 收银台 lookup。
 *
 * <h3>锁住的语义</h3>
 * <ul>
 *   <li>开卡：手机号 {@code ^1[3-9]\d{9}$}、姓名 1–32；同店手机号唯一（含停用）4001「该手机号已开卡」；
 *       并发同店同号只成功一条（{@code uk_member_store_phone} 兜底，{@link org.springframework.dao.DuplicateKeyException} 转 4001 不 5000）；
 *       余额固定 0；两店可同号（会员按门店隔离）；</li>
 *   <li>模拟充值：0.01–50000.00 两位小数；停用不可充 4001；只加余额与累计充值并写 RECHARGE 流水与操作日志，
 *       不写 payment_record、不进交班；</li>
 *   <li>停用启用：0/1，按 id 归属校验（越店 403、不存在 404）；不提供删除接口；</li>
 *   <li>门店口径：总部必传 storeId（缺 4001），店长本店、传他店 403；收银员 403；无令牌 401；</li>
 *   <li>lookup：仅令牌门店启用会员，手机号或姓名匹配，最多 10 条；空关键字返回空列表；不接受 storeId 参数/头（4001）。</li>
 * </ul>
 *
 * <p>只写测试库 {@code catering_order_test_iso}，每个用例自建门店/账号/会员，{@link #cleanUp()} 精确清理。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MemberTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private long storeA;
    private long storeB;
    private String managerAToken;
    private String managerAName;
    private String cashierAToken;
    private String hqToken;
    private final List<Long> createdUsers = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        String suffix = String.valueOf(System.nanoTime() % 100000);
        storeA = seedStore("S24M" + suffix, "I-24 会员测试甲店");
        storeB = seedStore("S24N" + suffix, "I-24 会员测试乙店");
        Credential manager = tokenFor(storeA, "MANAGER", "manager01", "Store@123", "I24 店长甲");
        managerAToken = manager.token();
        managerAName = "I24 店长甲";
        cashierAToken = tokenFor(storeA, "CASHIER", "cashier01", "Cashier@123", "I24 收银员甲").token();
        hqToken = hqToken();
    }

    @AfterEach
    void cleanUp() {
        for (Long store : List.of(storeA, storeB)) {
            jdbcTemplate.update("DELETE FROM member_transaction WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM member WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM operation_log WHERE store_id = ?", store);
            jdbcTemplate.update("DELETE FROM store WHERE id = ?", store);
        }
        for (Long userId : createdUsers) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdUsers.clear();
    }

    // ------------------------------------------------------------------ 开卡

    @Test
    @DisplayName("开卡校验：手机号/姓名非法 4001；成功余额 0；同店重复（含停用）4001；两店可同号；门店口径")
    void createValidationDuplicateAndStoreIsolation() throws Exception {
        var badPhone = create(managerAToken, null, body("12345", "张三"));
        assertThat(badPhone.getStatus()).isEqualTo(400);
        assertThat(body(badPhone).get("code").asInt()).isEqualTo(4001);
        assertThat(body(badPhone).get("message").asText()).contains("手机号");

        var emptyName = create(managerAToken, null, body("13800001111", "  "));
        assertThat(emptyName.getStatus()).isEqualTo(400);
        assertThat(body(emptyName).get("code").asInt()).isEqualTo(4001);
        var longName = create(managerAToken, null, body("13800001111", "名".repeat(33)));
        assertThat(longName.getStatus()).isEqualTo(400);
        assertThat(body(longName).get("code").asInt()).isEqualTo(4001);

        // 店长开卡：门店取令牌门店
        JsonNode created = okData(create(managerAToken, null, body("13800001111", "张三")));
        long memberId = created.get("id").asLong();
        assertThat(created.get("storeId").asLong()).isEqualTo(storeA);
        assertThat(created.get("phone").asText()).isEqualTo("13800001111");
        assertThat(created.get("name").asText()).isEqualTo("张三");
        assertThat(new BigDecimal(created.get("balance").asText())).isEqualByComparingTo("0.00");
        assertThat(new BigDecimal(created.get("totalRecharge").asText())).isEqualByComparingTo("0.00");
        assertThat(new BigDecimal(created.get("totalPay").asText())).isEqualByComparingTo("0.00");
        assertThat(created.get("status").asInt()).isEqualTo(1);
        assertThat(created.get("statusLabel").asText()).isEqualTo("正常");
        assertThat(latestMemberLog(memberId, "会员开卡")).isNotNull();

        // 同店重复（含已停用）→ 4001「该手机号已开卡」
        var duplicate = create(managerAToken, null, body("13800001111", "张三二号"));
        assertThat(duplicate.getStatus()).isEqualTo(400);
        assertThat(body(duplicate).get("code").asInt()).isEqualTo(4001);
        assertThat(body(duplicate).get("message").asText()).isEqualTo("该手机号已开卡");
        okData(patchStatus(managerAToken, memberId, 0));
        var duplicateDisabled = create(managerAToken, null, body("13800001111", "张三三号"));
        assertThat(duplicateDisabled.getStatus()).isEqualTo(400);
        assertThat(body(duplicateDisabled).get("message").asText()).isEqualTo("该手机号已开卡");

        // 两店可同号（会员按门店隔离）
        JsonNode otherStore = okData(create(hqToken, storeB, body("13800001111", "张三乙店")));
        assertThat(otherStore.get("storeId").asLong()).isEqualTo(storeB);

        // 店长传他店 → 403；总部缺 storeId → 4001；总部传不存在的门店 → 4001
        var cross = create(managerAToken, storeB, body("13800009999", "跨店"));
        assertThat(cross.getStatus()).isEqualTo(403);
        var hqNoStore = create(hqToken, null, body("13800008888", "总部无店"));
        assertThat(hqNoStore.getStatus()).isEqualTo(400);
        assertThat(body(hqNoStore).get("code").asInt()).isEqualTo(4001);
        var hqBadStore = create(hqToken, 99999999L, body("13800007777", "总部错店"));
        assertThat(hqBadStore.getStatus()).isEqualTo(400);
        assertThat(body(hqBadStore).get("code").asInt()).isEqualTo(4001);
    }

    @Test
    @DisplayName("并发同店同手机号开卡：唯一键兜底只成功一条，另一条 4001「该手机号已开卡」且不是 5000")
    void concurrentCreateSamePhoneOnlyOneSucceeds() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<MockHttpServletResponse>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await(5, TimeUnit.SECONDS);
                    return create(managerAToken, null, body("13800001234", "并发会员"));
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            int success = 0;
            int rejected = 0;
            for (Future<MockHttpServletResponse> future : futures) {
                MockHttpServletResponse response = future.get(20, TimeUnit.SECONDS);
                if (response.getStatus() == 200) {
                    success++;
                } else {
                    assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(400);
                    assertThat(body(response).get("code").asInt()).isEqualTo(4001);
                    assertThat(body(response).get("message").asText()).isEqualTo("该手机号已开卡");
                    rejected++;
                }
            }
            assertThat(success).isEqualTo(1);
            assertThat(rejected).isEqualTo(1);
            Integer rows = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM member WHERE store_id = ? AND phone = '13800001234'",
                    Integer.class, storeA);
            assertThat(rows).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ 充值

    @Test
    @DisplayName("模拟充值：0.01–50000.00 两位小数、停用不可充；写 RECHARGE 流水与日志，不写 payment_record / shift_record")
    void rechargeBoundariesLedgerAndNoPaymentRecord() throws Exception {
        long memberId = createMember(managerAToken, null, "13800002222", "李四");

        JsonNode first = okData(recharge(managerAToken, memberId, "0.01"));
        assertThat(new BigDecimal(first.get("balance").asText())).isEqualByComparingTo("0.01");
        assertThat(new BigDecimal(first.get("totalRecharge").asText())).isEqualByComparingTo("0.01");

        JsonNode second = okData(recharge(managerAToken, memberId, "50000.00"));
        assertThat(new BigDecimal(second.get("balance").asText())).isEqualByComparingTo("50000.01");
        assertThat(new BigDecimal(second.get("totalRecharge").asText())).isEqualByComparingTo("50000.01");

        assertCode(recharge(managerAToken, memberId, "0"), 4001);
        assertCode(recharge(managerAToken, memberId, "0.001"), 4001);
        assertCode(recharge(managerAToken, memberId, "50000.01"), 4001);
        assertCode(submitJson("/api/admin/members/" + memberId + "/recharge", managerAToken, Map.of(),
                null, null), 4001);

        // 充值不写支付记录、不进交班、不进报表
        assertThat(count("SELECT COUNT(*) FROM payment_record WHERE store_id = ?", storeA)).isZero();
        assertThat(count("SELECT COUNT(*) FROM shift_record WHERE store_id = ?", storeA)).isZero();

        // 流水与日志
        List<Map<String, Object>> txs = jdbcTemplate.queryForList(
                "SELECT * FROM member_transaction WHERE store_id = ? AND member_id = ? ORDER BY id",
                storeA, memberId);
        assertThat(txs).hasSize(2);
        assertThat(((Number) txs.get(0).get("type")).intValue()).isEqualTo(1);
        assertThat((BigDecimal) txs.get(0).get("amount")).isEqualByComparingTo("0.01");
        assertThat((BigDecimal) txs.get(0).get("balance_after")).isEqualByComparingTo("0.01");
        assertThat((BigDecimal) txs.get(1).get("balance_after")).isEqualByComparingTo("50000.01");
        assertThat(txs.get(0).get("operator_name")).isEqualTo(managerAName);
        assertThat(count("SELECT COUNT(*) FROM operation_log WHERE store_id = ? AND object_type = 'member' "
                + "AND object_id = ? AND action = '会员充值'", storeA, memberId)).isEqualTo(2);

        // 停用不可充
        okData(patchStatus(managerAToken, memberId, 0));
        var disabled = recharge(managerAToken, memberId, "10.00");
        assertThat(disabled.getStatus()).isEqualTo(400);
        assertThat(body(disabled).get("code").asInt()).isEqualTo(4001);
        assertThat(body(disabled).get("message").asText()).contains("已停用");
        assertThat(balanceOf(memberId)).isEqualByComparingTo("50000.01");
    }

    // ------------------------------------------------------------------ 流水查询

    @Test
    @DisplayName("流水查询：时间倒序、type 筛选、分页边界、归属校验 403/404、收银员 403、无令牌 401")
    void transactionsOrderingFilterPagingAndScope() throws Exception {
        long memberId = createMember(managerAToken, null, "13800003333", "王五");
        okData(recharge(managerAToken, memberId, "10.00"));
        okData(recharge(managerAToken, memberId, "20.00"));

        JsonNode all = okData(getJson("/api/admin/members/" + memberId + "/transactions", managerAToken, null, null));
        assertThat(all.get("total").asLong()).isEqualTo(2);
        JsonNode first = all.get("list").get(0);
        assertThat(first.get("type").asInt()).isEqualTo(1);
        assertThat(first.get("typeLabel").asText()).isEqualTo("充值");
        assertThat(new BigDecimal(first.get("amount").asText())).isEqualByComparingTo("20.00");
        assertThat(new BigDecimal(first.get("balanceAfter").asText())).isEqualByComparingTo("30.00");
        assertThat(first.get("operatorName").asText()).isEqualTo(managerAName);
        assertThat(new BigDecimal(all.get("list").get(1).get("balanceAfter").asText())).isEqualByComparingTo("10.00");

        JsonNode onlyRecharge = okData(getJson("/api/admin/members/" + memberId + "/transactions",
                managerAToken, null, null, "type", "1"));
        assertThat(onlyRecharge.get("total").asLong()).isEqualTo(2);
        JsonNode onlyPay = okData(getJson("/api/admin/members/" + memberId + "/transactions",
                managerAToken, null, null, "type", "2"));
        assertThat(onlyPay.get("total").asLong()).isZero();
        assertThat(onlyPay.get("list")).isEmpty();

        JsonNode paged = okData(getJson("/api/admin/members/" + memberId + "/transactions",
                managerAToken, null, null, "pageSize", "1"));
        assertThat(paged.get("total").asLong()).isEqualTo(2);
        assertThat(paged.get("list")).hasSize(1);
        assertThat(new BigDecimal(paged.get("list").get(0).get("amount").asText())).isEqualByComparingTo("20.00");

        assertCode(getJson("/api/admin/members/" + memberId + "/transactions", managerAToken, null, null,
                "type", "9"), 4001);
        assertCode(getJson("/api/admin/members/" + memberId + "/transactions", managerAToken, null, null,
                "pageNum", "0"), 4001);
        assertCode(getJson("/api/admin/members/" + memberId + "/transactions", managerAToken, null, null,
                "pageSize", "101"), 4001);
        assertCode(getJson("/api/admin/members/999999999/transactions", managerAToken, null, null), 404);

        long otherMember = createMember(hqToken, storeB, "13800003333", "王五乙店");
        assertThat(getJson("/api/admin/members/" + otherMember + "/transactions", managerAToken, null, null)
                .getStatus()).isEqualTo(403);
        assertThat(getJson("/api/admin/members/" + otherMember + "/transactions", cashierAToken, null, null)
                .getStatus()).isEqualTo(403);
        assertThat(getJson("/api/admin/members/" + memberId + "/transactions", cashierAToken, null, null)
                .getStatus()).isEqualTo(403);
        assertThat(mockMvc.perform(get("/api/admin/members/" + memberId + "/transactions"))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
    }

    // ------------------------------------------------------------------ 状态与列表

    @Test
    @DisplayName("停用启用、列表门店口径与筛选：店长本店、总部必传 storeId、收银员 403；越店 403、不存在 404")
    void statusToggleListScopeAndFilters() throws Exception {
        long memberA = createMember(managerAToken, null, "13800004444", "赵六");
        long memberB = createMember(hqToken, storeB, "13800005555", "钱七乙店");

        JsonNode disabled = okData(patchStatus(managerAToken, memberA, 0));
        assertThat(disabled.get("status").asInt()).isZero();
        assertThat(disabled.get("statusLabel").asText()).isEqualTo("停用");
        JsonNode enabled = okData(patchStatus(managerAToken, memberA, 1));
        assertThat(enabled.get("status").asInt()).isEqualTo(1);
        assertThat(enabled.get("statusLabel").asText()).isEqualTo("正常");
        assertCode(patchStatus(managerAToken, memberA, 2), 4001);
        assertCode(patchStatus(managerAToken, 999999999L, 0), 404);
        assertThat(patchStatus(managerAToken, memberB, 0).getStatus()).isEqualTo(403);

        // 店长：只返回本店
        JsonNode listA = okData(getJson("/api/admin/members", managerAToken, null, null));
        assertThat(listA.get("total").asLong()).isEqualTo(1);
        assertThat(listA.get("list").get(0).get("id").asLong()).isEqualTo(memberA);
        assertThat(listA.get("list").get(0).get("storeId").asLong()).isEqualTo(storeA);
        assertThat(listA.get("list").get(0).get("storeName").asText()).isEqualTo("I-24 会员测试甲店");

        // 店长传他店 → 403（拦截器）
        assertThat(getJson("/api/admin/members", managerAToken, null, String.valueOf(storeB)).getStatus())
                .isEqualTo(403);

        // 总部：必传 storeId
        assertCode(getJson("/api/admin/members", hqToken, null, null), 4001);
        JsonNode hqB = okData(getJson("/api/admin/members", hqToken, null, String.valueOf(storeB)));
        assertThat(hqB.get("total").asLong()).isEqualTo(1);
        assertThat(hqB.get("list").get(0).get("id").asLong()).isEqualTo(memberB);

        // 关键字 / 状态 / 分页筛选
        JsonNode byName = okData(getJson("/api/admin/members", managerAToken, null, null, "keyword", "赵六"));
        assertThat(byName.get("total").asLong()).isEqualTo(1);
        JsonNode byPhone = okData(getJson("/api/admin/members", managerAToken, null, null, "keyword", "4444"));
        assertThat(byPhone.get("total").asLong()).isEqualTo(1);
        JsonNode noMatch = okData(getJson("/api/admin/members", managerAToken, null, null, "keyword", "不存在"));
        assertThat(noMatch.get("total").asLong()).isZero();
        okData(patchStatus(managerAToken, memberA, 0));
        assertThat(okData(getJson("/api/admin/members", managerAToken, null, null, "status", "0"))
                .get("total").asLong()).isEqualTo(1);
        assertThat(okData(getJson("/api/admin/members", managerAToken, null, null, "status", "1"))
                .get("total").asLong()).isZero();
        assertCode(getJson("/api/admin/members", managerAToken, null, null, "status", "3"), 4001);
        assertCode(getJson("/api/admin/members", managerAToken, null, null, "pageSize", "101"), 4001);
        assertCode(getJson("/api/admin/members", managerAToken, null, null, "pageNum", "0"), 4001);

        // 权限：收银员列表/开卡/充值/停用 均 403；无令牌 401
        assertThat(getJson("/api/admin/members", cashierAToken, null, null).getStatus()).isEqualTo(403);
        assertThat(create(cashierAToken, null, body("13800006666", "越权")).getStatus()).isEqualTo(403);
        assertThat(recharge(cashierAToken, memberA, "10.00").getStatus()).isEqualTo(403);
        assertThat(patchStatus(cashierAToken, memberA, 1).getStatus()).isEqualTo(403);
        assertThat(mockMvc.perform(get("/api/admin/members")).andReturn().getResponse().getStatus())
                .isEqualTo(401);

        // 总部可管理任意门店会员（越店不拦）
        JsonNode hqRecharge = okData(recharge(hqToken, memberB, "5.00"));
        assertThat(new BigDecimal(hqRecharge.get("balance").asText())).isEqualByComparingTo("5.00");
    }

    // ------------------------------------------------------------------ POS lookup

    @Test
    @DisplayName("收银台 lookup：仅本店启用会员、手机号或姓名匹配、最多 10 条、空关键字返回空、带 storeId 4001、总部 403、无令牌 401")
    void lookupReturnsOnlyOwnStoreEnabled() throws Exception {
        long enabled = createMember(managerAToken, null, "13800007777", "孙八");
        long disabled = createMember(managerAToken, null, "13800008888", "周九");
        okData(recharge(managerAToken, enabled, "66.00"));
        okData(patchStatus(managerAToken, disabled, 0));
        createMember(hqToken, storeB, "13800007777", "孙八乙店");

        var byPhone = getJson("/api/pos/member/lookup", cashierAToken, null, null, "keyword", "13800007777");
        assertThat(byPhone.getStatus()).isEqualTo(200);
        JsonNode list = okData(byPhone);
        assertThat(list).hasSize(1);
        assertThat(list.get(0).get("id").asLong()).isEqualTo(enabled);
        assertThat(list.get(0).get("name").asText()).isEqualTo("孙八");
        assertThat(list.get(0).get("phone").asText()).isEqualTo("13800007777");
        assertThat(new BigDecimal(list.get(0).get("balance").asText())).isEqualByComparingTo("66.00");

        // 停用会员不返回
        assertThat(okData(getJson("/api/pos/member/lookup", cashierAToken, null, null,
                "keyword", "13800008888"))).isEmpty();
        // 姓名匹配
        assertThat(okData(getJson("/api/pos/member/lookup", cashierAToken, null, null, "keyword", "孙八")))
                .hasSize(1);
        // 空关键字返回空列表（200）
        var empty = getJson("/api/pos/member/lookup", cashierAToken, null, null, "keyword", "  ");
        assertThat(empty.getStatus()).isEqualTo(200);
        assertThat(okData(empty)).isEmpty();

        // 最多 10 条
        for (int i = 1; i <= 12; i++) {
            jdbcTemplate.update("INSERT INTO member (store_id, phone, name, balance, total_recharge, total_pay, "
                            + "status, deleted) VALUES (?, ?, ?, 0.00, 0.00, 0.00, 1, 0)",
                    storeA, String.format("1390000%04d", i), "批量会员" + i);
        }
        assertThat(okData(getJson("/api/pos/member/lookup", cashierAToken, null, null, "keyword", "批量")))
                .hasSize(10);

        // 门店参数/头：4001；总部 403；无令牌 401
        assertCode(getJson("/api/pos/member/lookup", cashierAToken, storeA, null, "keyword", "孙八"), 4001);
        var headerStore = mockMvc.perform(get("/api/pos/member/lookup")
                        .header("Authorization", "Bearer " + cashierAToken)
                        .header("X-Store-Id", String.valueOf(storeA))
                        .param("keyword", "孙八"))
                .andReturn().getResponse();
        assertThat(headerStore.getStatus()).isEqualTo(400);
        assertThat(body(headerStore).get("code").asInt()).isEqualTo(4001);
        assertThat(getJson("/api/pos/member/lookup", hqToken, null, null, "keyword", "孙八").getStatus())
                .isEqualTo(403);
        assertThat(mockMvc.perform(get("/api/pos/member/lookup").param("keyword", "孙八"))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
    }

    // ------------------------------------------------------------------ 辅助

    private long createMember(String token, Long storeId, String phone, String name) throws Exception {
        return okData(create(token, storeId, body(phone, name))).get("id").asLong();
    }

    private Map<String, Object> body(String phone, String name) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("phone", phone);
        payload.put("name", name);
        return payload;
    }

    private MockHttpServletResponse create(String token, Long storeId, Map<String, Object> payload) throws Exception {
        String path = "/api/admin/members" + (storeId == null ? "" : "?storeId=" + storeId);
        return submitJson(path, token, payload, null, null);
    }

    private MockHttpServletResponse patchStatus(String token, long id, int status) throws Exception {
        return submitJson("/api/admin/members/" + id + "/status", token, Map.of("status", status), null, null,
                true);
    }

    private MockHttpServletResponse recharge(String token, long id, String amount) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("amount", new BigDecimal(amount));
        return submitJson("/api/admin/members/" + id + "/recharge", token, payload, null, null);
    }

    private MockHttpServletResponse submitJson(String path, String token, Map<String, Object> payload,
                                               Long headerStore, String paramStore) throws Exception {
        return submitJson(path, token, payload, headerStore, paramStore, false);
    }

    private MockHttpServletResponse submitJson(String path, String token, Map<String, Object> payload,
                                               Long headerStore, String paramStore, boolean patchMethod)
            throws Exception {
        MockHttpServletRequestBuilder request = patchMethod ? patch(path) : post(path);
        if (token != null) {
            request = request.header("Authorization", "Bearer " + token);
        }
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

    private MockHttpServletResponse getJson(String path, String token, Long headerStore, String paramStore,
                                            String... kv) throws Exception {
        MockHttpServletRequestBuilder request = get(path);
        if (token != null) {
            request = request.header("Authorization", "Bearer " + token);
        }
        if (headerStore != null) {
            request = request.header("X-Store-Id", String.valueOf(headerStore));
        }
        if (paramStore != null) {
            request = request.param("storeId", paramStore);
        }
        for (int i = 0; i + 1 < kv.length; i += 2) {
            request = request.param(kv[i], kv[i + 1]);
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private JsonNode okData(MockHttpServletResponse response) throws Exception {
        JsonNode body = body(response);
        assertThat(response.getStatus()).as(body.toString()).isEqualTo(200);
        assertThat(body.get("code").asInt()).isEqualTo(0);
        return body.get("data");
    }

    private void assertCode(MockHttpServletResponse response, int code) throws Exception {
        // 业务拒绝 4001 挂 HTTP 400；401/403/404 的 code 与 HTTP 同值
        assertThat(response.getStatus()).as(body(response).toString())
                .isEqualTo(code >= 4000 && code < 5000 ? 400 : code);
        assertThat(body(response).get("code").asInt()).isEqualTo(code);
    }

    private JsonNode body(MockHttpServletResponse response) throws Exception {
        String content = response.getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(content);
    }

    private Map<String, Object> latestMemberLog(long memberId, String action) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM operation_log WHERE object_type = 'member' AND object_id = ? AND action = ? "
                        + "ORDER BY id DESC LIMIT 1", memberId, action);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private BigDecimal balanceOf(long memberId) {
        return jdbcTemplate.queryForObject("SELECT balance FROM member WHERE id = ?", BigDecimal.class, memberId);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private long seedStore(String code, String name) {
        jdbcTemplate.update("DELETE FROM member_transaction WHERE store_id IN (SELECT id FROM store WHERE store_code = ?)",
                code);
        jdbcTemplate.update("DELETE FROM member WHERE store_id IN (SELECT id FROM store WHERE store_code = ?)", code);
        jdbcTemplate.update("DELETE FROM store WHERE store_code = ?", code);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, "
                + "deleted) VALUES (?, ?, '', '', 1, 0, 0)", code, name);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, code);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        return id;
    }

    private Credential tokenFor(long ownerStore, String role, String templateUsername, String password,
                                String realName) throws Exception {
        String username = "m24_" + role.toLowerCase() + "_" + (System.nanoTime() % 100000) + "_" + SEQ.incrementAndGet();
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                        + "status, deleted) SELECT ?, password, ?, '', ?, ?, 1, 0 FROM sys_user WHERE username = ?",
                username, realName, role, ownerStore, templateUsername);
        Long userId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        createdUsers.add(userId);
        return new Credential(userId, login(username, password));
    }

    private String hqToken() throws Exception {
        String username = "m24_hq_" + (System.nanoTime() % 100000) + "_" + SEQ.incrementAndGet();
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
