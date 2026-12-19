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

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * M-02 员工账号管理契约测试（任务书 3.4 A-06）。
 *
 * <p>覆盖：列表分页与字段（无 password）、门店口径、权限等级、新增/修改/重置的分支、
 * 越级与操作自己、最后一名店长（含并发）、停用即时生效、操作日志无明文、4005 文案唯一。
 *
 * <p>数据全部自建（门店、账号、角色），用户名统一 {@code m02} 前缀，{@code @AfterEach} 按前缀清干净；
 * 不动 init_data 的演示账号与门店。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AccountManagementTest {

    private static final String USER_PREFIX = "m02";
    private static final String DEFAULT_PASSWORD = "Store@123";
    /** manager01 的口令哈希，用来造测试账号——测试库里不出现任何明文口令常量。 */
    private static final String HASH_SOURCE_USER = "manager01";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DataSource dataSource;

    private final List<Long> createdStores = new ArrayList<>();
    private int seq = 0;

    @BeforeEach
    void setUp() {
        createdStores.clear();
        seq = 0;
    }

    @AfterEach
    void cleanUp() {
        // 先删日志（子查询依赖 sys_user），再删账号、角色、门店；只碰 m02 前缀与本次自建的门店
        jdbcTemplate.update("DELETE FROM operation_log WHERE object_type = 'sys_user' AND object_id IN "
                + "(SELECT id FROM (SELECT id FROM sys_user WHERE username LIKE '" + USER_PREFIX + "%') t)");
        jdbcTemplate.update("DELETE FROM sys_user WHERE username LIKE '" + USER_PREFIX + "%'");
        jdbcTemplate.update("DELETE FROM sys_role WHERE role_code LIKE '" + USER_PREFIX.toUpperCase() + "%'");
        for (Long storeId : createdStores) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM store WHERE id = ?", storeId);
        }
        createdStores.clear();
    }

    // ------------------------------------------------------------------ 列表

    @Test
    @DisplayName("列表：默认分页 20、字段齐全且不含 password、分页与筛选越界一律 4001")
    void listPagingFieldsAndBounds() throws Exception {
        long store = seedStore();
        String token = hqToken();

        for (int i = 0; i < 3; i++) {
            seedAccount("CASHIER", store, 1);
        }

        JsonNode page = okData(get("/api/admin/accounts?storeId=" + store).header("Authorization", bearer(token)));
        assertThat(page.path("pageNum").asInt()).isEqualTo(1);
        assertThat(page.path("pageSize").asInt()).isEqualTo(20);
        assertThat(page.path("total").asLong()).isEqualTo(3);

        JsonNode row = page.path("list").get(0);
        List<String> fields = new ArrayList<>();
        row.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).as("行字段：%s", fields)
                .contains("id", "username", "realName", "phone", "roleCode", "roleName",
                        "storeId", "storeName", "status", "statusLabel", "createdAt", "updatedAt")
                .doesNotContain("password");
        assertThat(row.has("password")).as("列表不得出现 password").isFalse();
        assertThat(row.path("statusLabel").asText()).isEqualTo("启用");
        assertThat(row.path("roleName").asText()).isEqualTo("收银员");

        // 分页边界：手工校验成 4001（@Min/@Max 在 @RequestParam 上不生效，见 AccountController 注释）
        assertCode(get("/api/admin/accounts?storeId=" + store + "&pageSize=101").header("Authorization", bearer(token)), 4001);
        assertCode(get("/api/admin/accounts?storeId=" + store + "&pageNum=0").header("Authorization", bearer(token)), 4001);
        // 筛选值越界
        assertCode(get("/api/admin/accounts?storeId=" + store + "&status=2").header("Authorization", bearer(token)), 4001);
        assertCode(get("/api/admin/accounts?storeId=" + store + "&roleCode=BOSS").header("Authorization", bearer(token)), 4001);
    }

    @Test
    @DisplayName("门店口径：总部缺 storeId 4001、storeId=0 只返回总部账号、店长只返回本店员工账号、店长传他店 403")
    void listStoreScopeByRole() throws Exception {
        long storeA = seedStore();
        long storeB = seedStore();
        String managerA = seedAccountToken("MANAGER", storeA);
        seedAccount("CASHIER", storeA, 1);
        seedAccount("CASHIER", storeB, 1);
        String hq = hqToken();

        // 总部缺 storeId
        assertCode(get("/api/admin/accounts").header("Authorization", bearer(hq)), 4001);

        // 总部 storeId=0：只有总部账号，且不含任何门店账号
        JsonNode hqRows = okData(get("/api/admin/accounts?storeId=0").header("Authorization", bearer(hq)));
        assertThat(hqRows.path("total").asLong()).isGreaterThanOrEqualTo(1);
        for (JsonNode row : hqRows.path("list")) {
            assertThat(row.path("storeId").asLong()).as("storeId=0 只应返回总部账号").isZero();
            assertThat(row.path("roleCode").asText()).isEqualTo("HQ_ADMIN");
        }

        // 总部看门店：可查看该店全部账号（店长 + 收银员，收银员只读，写操作在其它用例验证）
        JsonNode hqStoreRows = okData(get("/api/admin/accounts?storeId=" + storeA).header("Authorization", bearer(hq)));
        assertThat(hqStoreRows.path("total").asLong()).isEqualTo(2);

        // 店长：只返回本店员工账号（当前 CASHIER），不含店长/总部账号
        JsonNode managerRows = okData(get("/api/admin/accounts").header("Authorization", bearer(managerA)));
        assertThat(managerRows.path("total").asLong()).isEqualTo(1);
        for (JsonNode row : managerRows.path("list")) {
            assertThat(row.path("storeId").asLong()).isEqualTo(storeA);
            assertThat(row.path("roleCode").asText()).isEqualTo("CASHIER");
        }
        // 店长按店长/总部角色筛选被拒 403（严格分层）
        assertCode(get("/api/admin/accounts?roleCode=MANAGER").header("Authorization", bearer(managerA)), 403);
        assertCode(get("/api/admin/accounts?roleCode=HQ_ADMIN").header("Authorization", bearer(managerA)), 403);

        // 店长传他店：StoreScopeInterceptor 403
        assertCode(get("/api/admin/accounts?storeId=" + storeB).header("Authorization", bearer(managerA)), 403);
    }

    @Test
    @DisplayName("鉴权与权限：无令牌 401、收银员无 account:manage 403")
    void authAndPermissionBranches() throws Exception {
        long store = seedStore();
        String cashier = seedAccountToken("CASHIER", store);

        assertThat(perform(get("/api/admin/accounts?storeId=" + store), null).getStatus()).isEqualTo(401);
        assertCode(get("/api/admin/accounts?storeId=" + store).header("Authorization", bearer(cashier)), 403);
        assertCode(get("/api/admin/accounts").header("Authorization", bearer(cashier)), 403);
    }

    // ------------------------------------------------------------------ 新增

    @Test
    @DisplayName("新增校验：用户名重复 / 密码不合规 / 角色非法 / 角色未启用 / 门店不存在 一律 4001")
    void createValidationBranches() throws Exception {
        long store = seedStore();
        String hq = hqToken();
        String username = nextUsername("dup");
        seedAccount("CASHIER", store, 1, username);

        assertCode(create(hq, store, createBody(username, "Passw0rd1", "MANAGER")), 4001);
        assertCode(create(hq, store, createBody(nextUsername("pwd"), "abcdefgh", "MANAGER")), 4001);
        assertCode(create(hq, store, createBody(nextUsername("pwd"), "12345678", "MANAGER")), 4001);
        assertCode(create(hq, store, createBody(nextUsername("pwd"), "Ab1", "MANAGER")), 4001);
        assertCode(create(hq, store, createBody(nextUsername("role"), "Passw0rd1", "BOSS")), 4001);

        // 角色存在但已停用
        String offRole = USER_PREFIX.toUpperCase() + "_OFF";
        jdbcTemplate.update("INSERT INTO sys_role (role_code, role_name, permission, status, store_id, deleted) "
                + "VALUES (?, '测试停用角色', '', 0, 0, 0)", offRole);
        assertCode(create(hq, store, createBody(nextUsername("off"), "Passw0rd1", offRole)), 4001);

        // 门店不存在
        assertCode(create(hq, 999_999_999L, createBody(nextUsername("store"), "Passw0rd1", "MANAGER")), 4001);
        // 总部缺 storeId
        assertCode(perform(post("/api/admin/accounts")
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody(nextUsername("nostore"), "Passw0rd1", "MANAGER")), hq), 4001);
    }

    @Test
    @DisplayName("越级创建：总部建 HQ_ADMIN / 收银员 403、店长建 MANAGER 403；店长建本店收银员允许")
    void createRoleEscalationForbidden() throws Exception {
        long store = seedStore();
        String hq = hqToken();
        String manager = seedAccountToken("MANAGER", store);

        assertCode(create(hq, 0L, createBody(nextUsername("hq"), "Passw0rd1", "HQ_ADMIN")), 403);
        // 严格分层：总部只管理店长，不能直接创建收银员等员工账号
        assertCode(create(hq, store, createBody(nextUsername("hqcash"), "Passw0rd1", "CASHIER")), 403);
        assertCode(create(manager, null, createBody(nextUsername("mgr"), "Passw0rd1", "MANAGER")), 403);

        // 店长建本店收银员是允许的
        MockHttpServletResponse created = create(manager, null, createBody(nextUsername("ok"), "Passw0rd1", "CASHIER"));
        assertThat(body(created).path("code").asInt()).isZero();
        assertThat(body(created).path("data").path("storeId").asLong()).isEqualTo(store);
        assertThat(body(created).path("data").has("password")).isFalse();
    }

    @Test
    @DisplayName("严格分层：总部只管理店长；可查看门店全部账号，但收银员新增/改/重置/角色调整一律 403")
    void hqManagesManagersOnly() throws Exception {
        long storeA = seedStore();
        long storeB = seedStore();
        String hq = hqToken();
        long managerA = seedAccount("MANAGER", storeA, 1);
        long cashierA = seedAccount("CASHIER", storeA, 1);
        long cashierB = seedAccount("CASHIER", storeB, 1);

        // 总部不能直接创建收银员（收银员由门店店长创建）
        assertCode(create(hq, storeA, createBody(nextUsername("hqca"), "Passw0rd1", "CASHIER")), 403);
        assertCode(create(hq, storeB, createBody(nextUsername("hqcb"), "Passw0rd1", "CASHIER")), 403);

        // 总部可查看门店全部账号（店长 + 收银员）
        JsonNode page = okData(get("/api/admin/accounts?storeId=" + storeA).header("Authorization", bearer(hq)));
        assertThat(page.path("total").asLong()).isEqualTo(2);

        // 总部不能操作收银员：改名/停用、重置密码、跨店收银员均 403
        assertCode(perform(put("/api/admin/accounts/" + cashierA)
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("越级改收银员", "CASHIER", 0)), hq), 403);
        assertCode(perform(post("/api/admin/accounts/" + cashierA + "/reset-password")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"newPassword\":\"Passw0rd1\"}"), hq), 403);
        assertCode(perform(put("/api/admin/accounts/" + cashierB)
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("越级改他店收银员", "CASHIER", 1)), hq), 403);

        // 总部不能把店长降级为收银员（角色分配也被层级限制）
        assertCode(perform(put("/api/admin/accounts/" + managerA)
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("降级店长", "CASHIER", 1)), hq), 403);

        // 总部可正常管理店长：改名、重置密码；补第二名店长后可停用
        MockHttpServletResponse updated = perform(put("/api/admin/accounts/" + managerA)
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("店长改名", "MANAGER", 1)), hq);
        assertThat(body(updated).path("code").asInt()).isZero();
        assertThat(body(updated).path("data").path("realName").asText()).isEqualTo("店长改名");
        assertThat(body(perform(post("/api/admin/accounts/" + managerA + "/reset-password")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"newPassword\":\"Another2026\"}"), hq)).path("code").asInt()).isZero();
        seedAccount("MANAGER", storeA, 1);
        assertThat(body(perform(put("/api/admin/accounts/" + managerA)
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("停用店长", "MANAGER", 0)), hq)).path("code").asInt()).isZero();
    }

    @Test
    @DisplayName("严格分层：店长只查看/管理本店员工账号；同店其他店长、自己、他店一律 403")
    void managerListsAndManagesOwnStoreStaffOnly() throws Exception {
        long storeA = seedStore();
        long storeB = seedStore();
        String managerA = seedAccountToken("MANAGER", storeA);
        long otherManagerA = seedAccount("MANAGER", storeA, 1);
        long staffA = seedAccount("CASHIER", storeA, 1);
        long staffB = seedAccount("CASHIER", storeB, 1);

        // 列表只含本店员工账号（不含两名店长）
        JsonNode page = okData(get("/api/admin/accounts").header("Authorization", bearer(managerA)));
        assertThat(page.path("total").asLong()).isEqualTo(1);
        assertThat(page.path("list").get(0).path("id").asLong()).isEqualTo(staffA);
        assertThat(page.path("list").get(0).path("roleCode").asText()).isEqualTo("CASHIER");
        // 可按 CASHIER 筛选；按 MANAGER / HQ_ADMIN 筛选 403
        assertThat(okData(get("/api/admin/accounts?roleCode=CASHIER").header("Authorization", bearer(managerA)))
                .path("total").asLong()).isEqualTo(1);
        assertCode(get("/api/admin/accounts?roleCode=MANAGER").header("Authorization", bearer(managerA)), 403);
        assertCode(get("/api/admin/accounts?roleCode=HQ_ADMIN").header("Authorization", bearer(managerA)), 403);

        // 店长可管理本店收银员：创建、改名、重置密码、停用启用
        assertCode(create(managerA, storeB, createBody(nextUsername("xstore"), "Passw0rd1", "CASHIER")), 403);
        MockHttpServletResponse created = create(managerA, null, createBody(nextUsername("staff"), "Passw0rd1", "CASHIER"));
        assertThat(body(created).path("code").asInt()).isZero();
        assertThat(body(created).path("data").path("storeId").asLong()).isEqualTo(storeA);
        long newStaffId = body(created).path("data").path("id").asLong();
        assertThat(body(perform(put("/api/admin/accounts/" + staffA)
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("收银员改名", "CASHIER", 1)), managerA)).path("code").asInt()).isZero();
        assertThat(body(perform(post("/api/admin/accounts/" + staffA + "/reset-password")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"newPassword\":\"Another2026\"}"), managerA)).path("code").asInt()).isZero();
        assertThat(body(perform(put("/api/admin/accounts/" + newStaffId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("新收银员", "CASHIER", 0)), managerA)).path("code").asInt()).isZero();

        // 店长不能创建店长
        assertCode(create(managerA, null, createBody(nextUsername("mgr"), "Passw0rd1", "MANAGER")), 403);

        // 店长不能管理同店其他店长（改、降级、重置均 403）
        assertCode(perform(put("/api/admin/accounts/" + otherManagerA)
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("越级改店长", "MANAGER", 1)), managerA), 403);
        assertCode(perform(put("/api/admin/accounts/" + otherManagerA)
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("越级降级店长", "CASHIER", 1)), managerA), 403);
        assertCode(perform(post("/api/admin/accounts/" + otherManagerA + "/reset-password")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"newPassword\":\"Passw0rd1\"}"), managerA), 403);

        // 店长不能跨店管理他店收银员
        assertCode(perform(put("/api/admin/accounts/" + staffB)
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("跨店改", "CASHIER", 0)), managerA), 403);
        assertCode(perform(post("/api/admin/accounts/" + staffB + "/reset-password")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"newPassword\":\"Passw0rd1\"}"), managerA), 403);
    }

    @Test
    @DisplayName("总部跨店建账号成功：账号落在目标门店、列表可见、新密码可登录")
    void hqCreatesAccountInOtherStore() throws Exception {
        long store = seedStore();
        String hq = hqToken();
        String username = nextUsername("hqcreate");

        MockHttpServletResponse created = create(hq, store, createBody(username, "Passw0rd1", "MANAGER"));
        JsonNode data = body(created).path("data");
        assertThat(data.path("storeId").asLong()).isEqualTo(store);
        assertThat(data.path("storeName").asText()).isNotEmpty();
        assertThat(data.path("statusLabel").asText()).isEqualTo("启用");

        JsonNode page = okData(get("/api/admin/accounts?storeId=" + store).header("Authorization", bearer(hq)));
        assertThat(page.path("total").asLong()).isEqualTo(1);
        assertThat(page.path("list").get(0).path("username").asText()).isEqualTo(username);

        assertThat(login(username, "Passw0rd1")).as("新账号可用新密码登录").isNotBlank();
    }

    // ------------------------------------------------------------------ 修改

    @Test
    @DisplayName("修改：请求体带 username 与 storeId 也不生效；只改 realName/phone/roleCode/status")
    void updateIgnoresUsernameAndStoreId() throws Exception {
        long store = seedStore();
        long otherStore = seedStore();
        String hq = hqToken();
        String username = nextUsername("ign");
        // 严格分层下总部只管理店长账号，这里用店长目标验证字段不可篡改
        long id = seedAccount("MANAGER", store, 1, username);

        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("realName", "改名后");
        raw.put("phone", "13900000000");
        raw.put("roleCode", "MANAGER");
        raw.put("status", 1);
        raw.put("username", "hacked_username");
        raw.put("storeId", otherStore);

        MockHttpServletResponse response = perform(put("/api/admin/accounts/" + id)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(raw)), hq);
        assertThat(body(response).path("code").asInt()).isZero();
        assertThat(body(response).path("data").path("realName").asText()).isEqualTo("改名后");

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT username, store_id FROM sys_user WHERE id = ?", id);
        assertThat(row.get("username")).as("username 不可改").isEqualTo(username);
        assertThat(((Number) row.get("store_id")).longValue()).as("storeId 不可改").isEqualTo(store);
    }

    @Test
    @DisplayName("越权修改：店长改他店账号 403、停用自己 403、改自己角色 403、重置自己密码 403")
    void updateCrossStoreAndSelfForbidden() throws Exception {
        long storeA = seedStore();
        long storeB = seedStore();
        long managerId = seedAccount("MANAGER", storeA, 1);
        String managerToken = login(
                jdbcTemplate.queryForObject("SELECT username FROM sys_user WHERE id = ?", String.class, managerId),
                DEFAULT_PASSWORD);
        long foreignId = seedAccount("CASHIER", storeB, 1);

        assertCode(perform(put("/api/admin/accounts/" + foreignId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("他店", "CASHIER", 1)), managerToken), 403);

        assertCode(perform(put("/api/admin/accounts/" + managerId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("改自己", "MANAGER", 0)), managerToken), 403);

        assertCode(perform(put("/api/admin/accounts/" + managerId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("改自己", "CASHIER", 1)), managerToken), 403);

        assertCode(perform(post("/api/admin/accounts/" + managerId + "/reset-password")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"newPassword\":\"Passw0rd1\"}"), managerToken), 403);
    }

    @Test
    @DisplayName("最后一名店长：停用 4001、降级为收银员被严格分层 403；有第二名店长后可停用")
    void lastManagerCannotBeDisabledOrDowngraded() throws Exception {
        long store = seedStore();
        String hq = hqToken();
        long onlyManager = seedAccount("MANAGER", store, 1);

        assertCode(perform(put("/api/admin/accounts/" + onlyManager)
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("停用唯一店长", "MANAGER", 0)), hq), 4001);
        // 严格分层：总部只能分配 MANAGER，不能把店长降级为收银员
        assertCode(perform(put("/api/admin/accounts/" + onlyManager)
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("降级唯一店长", "CASHIER", 1)), hq), 403);

        // 仍是启用状态，没被误改
        assertThat(count("SELECT COUNT(*) FROM sys_user WHERE id = ? AND status = 1 AND role_code = 'MANAGER'",
                onlyManager)).isEqualTo(1);

        // 加第二名店长后可以停用
        seedAccount("MANAGER", store, 1);
        assertThat(body(perform(put("/api/admin/accounts/" + onlyManager)
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("停用唯一店长", "MANAGER", 0)), hq)).path("code").asInt()).isZero();
    }

    /**
     * 双连接用例（M1）：**不靠时序**，两条独立连接按固定顺序交错。
     *
     * <p>名称不能再叫「写偏斜」：M1 的双连接实测证明，InnoDB 对 DML 子查询做的是隐式锁定读，
     * 写偏斜在 MySQL 上不成立（该判断已撤回）。本用例锁定的是修复**后**的语义：
     * 第一条提交后，第二条以当前读（{@code FOR UPDATE}）看到最新状态，干净地拒绝。
     *
     * <p><b>它不是回归防线</b>：这个顺序下旧实现（UPDATE + EXISTS）同样会通过——第一条提交后，
     * EXISTS 的隐式当前读也能看到最新状态。真正的回归防线是走真实 endpoint 的
     * {@link #concurrentDisableKeepsAtLeastOneManager()}（旧实现在那里会死锁 → 5000）。
     * 变异验证（把守卫改回 EXISTS 后跑全量）：本用例<strong>绿</strong>，而
     * {@code concurrentDisableKeepsAtLeastOneManager} 红（{@code code=[0, 5000]}）。
     * 日志：{@code docs/evidence/m02-m1-mutation-exists.txt}。
     */
    @Test
    @DisplayName("最后一名店长守卫：第一条提交后，第二条以当前读拒绝（双连接固定顺序）")
    void lastManagerGuardRejectsSecondAfterFirstCommits() throws Exception {
        long store = seedStore();
        long first = seedAccount("MANAGER", store, 1);
        long second = seedAccount("MANAGER", store, 1);

        boolean firstApplied;
        boolean secondApplied;
        try (Connection c1 = dataSource.getConnection(); Connection c2 = dataSource.getConnection()) {
            c1.setAutoCommit(false);
            c2.setAutoCommit(false);
            try {
                // ① 两条连接各做一次普通 SELECT：在 RR 下固定读视图（第二条连接若不靠锁就会拿到旧快照）
                plainSelect(c1, first);
                plainSelect(c2, second);
                // ② 事务 1：先锁后判 + 停用 + 提交（锁保持到提交）
                firstApplied = disableWithLockedGuard(c1, store, first);
                c1.commit();
                // ③ 事务 2：FOR UPDATE 是当前读，等锁释放后只看到自己一名启用店长 → 拒绝，不写库
                secondApplied = disableWithLockedGuard(c2, store, second);
                c2.commit();
            } catch (Exception e) {
                c1.rollback();
                c2.rollback();
                throw e;
            }
        }

        assertThat(firstApplied ^ secondApplied).as("必须恰好一个成功，实际 first=%s second=%s",
                firstApplied, secondApplied).isTrue();
        assertThat(count("SELECT COUNT(*) FROM sys_user WHERE store_id = ? AND role_code = 'MANAGER' "
                + "AND status = 1 AND deleted = 0", store)).as("门店必须保留一名启用店长").isEqualTo(1);
    }

    /**
     * 端到端并发用例（走真实 endpoint）：**这是唯一能防回归的并发防线**——
     * 旧实现（UPDATE + EXISTS）在这里会死锁 → {@code DeadlockLoserDataAccessException} → 5000，
     * 或阻塞到 {@code innodb_lock_wait_timeout}，不依赖「测试与守卫语句逐字对应」。
     *
     * <p>新实现（先锁后判 + 当前读）下结果是确定的：一个成功、另一个 4001；
     * 不会两个都拒绝，也不会出现 5000 / 异常 / 超时。
     */
    @Test
    @DisplayName("并发停用同店两名店长（MockMvc 端到端）：恰好一个成功、另一个 4001，且都在 10 秒内返回")
    void concurrentDisableKeepsAtLeastOneManager() throws Exception {
        long store = seedStore();
        String hq = hqToken();
        long first = seedAccount("MANAGER", store, 1);
        long second = seedAccount("MANAGER", store, 1);

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Future<Integer>> futures = new ArrayList<>();
        try {
            for (long id : List.of(first, second)) {
                futures.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    MockHttpServletResponse response = perform(put("/api/admin/accounts/" + id)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(updateBody("并发停用", "MANAGER", 0)), hq);
                    return body(response).path("code").asInt();
                }));
            }
            start.countDown();
            List<Integer> codes = new ArrayList<>();
            for (Future<Integer> future : futures) {
                // 超时即失败：不允许靠锁等待（innodb_lock_wait_timeout 默认 50s）兜底
                codes.add(future.get(10, TimeUnit.SECONDS));
            }
            assertThat(codes.stream().sorted().toList())
                    .as("必须恰好一个成功、另一个 4001（不能是 5000 / 异常 / 超时），实际 code=%s", codes)
                    .containsExactly(0, 4001);
            assertThat(count("SELECT COUNT(*) FROM sys_user WHERE store_id = ? AND role_code = 'MANAGER' "
                    + "AND status = 1 AND deleted = 0", store)).as("门店必须保留一名启用店长").isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("停用即时生效：停用后该账号已签发令牌下一次请求即 401，重新启用后可再登录")
    void disableTakesEffectImmediately() throws Exception {
        long store = seedStore();
        // 严格分层：停用收银员由本店店长操作（总部只管店长）
        String manager = seedAccountToken("MANAGER", store);
        String username = nextUsername("live");
        long id = seedAccount("CASHIER", store, 1, username);
        String token = login(username, DEFAULT_PASSWORD);

        // 停用前可用
        assertThat(perform(get("/api/auth/me"), token).getStatus()).isEqualTo(200);

        assertThat(body(perform(put("/api/admin/accounts/" + id)
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("停用", "CASHIER", 0)), manager)).path("code").asInt()).isZero();
        assertThat(perform(get("/api/auth/me"), token).getStatus()).as("停用后旧令牌必须 401").isEqualTo(401);
        assertThat(body(perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(loginBody(username, DEFAULT_PASSWORD)))).path("code").asInt())
                .as("停用后不能登录").isEqualTo(4005);

        // 重新启用后可以登录
        assertThat(body(perform(put("/api/admin/accounts/" + id)
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("启用", "CASHIER", 1)), manager)).path("code").asInt()).isZero();
        assertThat(login(username, DEFAULT_PASSWORD)).isNotBlank();
    }

    // ------------------------------------------------------------------ 重置密码

    @Test
    @DisplayName("重置密码：新密码可登录、旧密码 4005；响应与操作日志都不含明文")
    void resetPasswordFlow() throws Exception {
        long store = seedStore();
        // 严格分层：重置收银员密码由本店店长操作（总部只管店长）
        String manager = seedAccountToken("MANAGER", store);
        String username = nextUsername("reset");
        long id = seedAccount("CASHIER", store, 1, username);
        String newPassword = "NewPass2026";

        MockHttpServletResponse response = perform(post("/api/admin/accounts/" + id + "/reset-password")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"newPassword\":\"" + newPassword + "\"}"), manager);
        assertThat(body(response).path("code").asInt()).isZero();
        String raw = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(raw).as("响应不得回显新密码").doesNotContain(newPassword);
        assertThat(body(response).path("data").isNull()).as("data 为空").isTrue();

        assertThat(body(perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(loginBody(username, DEFAULT_PASSWORD)))).path("code").asInt())
                .as("旧密码应失败").isEqualTo(4005);
        assertThat(login(username, newPassword)).as("新密码应可登录").isNotBlank();

        List<Map<String, Object>> logs = jdbcTemplate.queryForList(
                "SELECT action, detail FROM operation_log WHERE object_type = 'sys_user' AND object_id = ?", id);
        assertThat(logs).as("应写入重置密码日志").anyMatch(log -> "重置密码".equals(log.get("action")));
        for (Map<String, Object> log : logs) {
            String detail = String.valueOf(log.get("detail"));
            assertThat(detail).as("日志不得含新密码").doesNotContain(newPassword);
            assertThat(detail).as("日志不得含旧密码").doesNotContain(DEFAULT_PASSWORD);
            assertThat(detail).as("日志不得含哈希").doesNotContain("$2a$");
        }
    }

    // ------------------------------------------------------------------ 日志与 4005

    @Test
    @DisplayName("操作日志：新增/修改/停用/启用/重置五种动作都落库，detail 不含任何口令")
    void operationLogRecordsAllActions() throws Exception {
        long store = seedStore();
        // 严格分层：收银员的新增/修改/停用/启用/重置由本店店长操作
        String manager = seedAccountToken("MANAGER", store);
        String username = nextUsername("log");
        String password = "Passw0rd1";

        long id = body(create(manager, null, createBody(username, password, "CASHIER"))).path("data").path("id").asLong();
        perform(put("/api/admin/accounts/" + id).contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("改姓名", "CASHIER", 1)), manager);
        perform(put("/api/admin/accounts/" + id).contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("改姓名", "CASHIER", 0)), manager);
        perform(put("/api/admin/accounts/" + id).contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("改姓名", "CASHIER", 1)), manager);
        perform(post("/api/admin/accounts/" + id + "/reset-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"newPassword\":\"Another2026\"}"), manager);

        List<Map<String, Object>> logs = jdbcTemplate.queryForList(
                "SELECT action, detail, object_type FROM operation_log WHERE object_type = 'sys_user' "
                        + "AND object_id = ? ORDER BY id", id);
        List<String> actions = logs.stream().map(log -> String.valueOf(log.get("action"))).toList();
        assertThat(actions).as("动作：%s", actions)
                .contains("新增账号", "修改账号", "停用账号", "启用账号", "重置密码");
        for (Map<String, Object> log : logs) {
            String detail = String.valueOf(log.get("detail"));
            assertThat(detail).doesNotContain(password).doesNotContain("Another2026").doesNotContain("$2a$");
        }
    }

    @Test
    @DisplayName("4005 文案唯一：账号不存在 / 密码错误 / 账号停用 / 角色未配置或停用 四者 message 完全一致")
    void loginFailuresShareOneMessage() throws Exception {
        long store = seedStore();
        String username = nextUsername("msg");
        long id = seedAccount("CASHIER", store, 1, username);
        jdbcTemplate.update("UPDATE sys_user SET status = 0 WHERE id = ?", id);

        // 第四条分支：账号正常、口令正确，但 role_code 指向一个不存在的角色（toLoginUser 拒绝）
        String ghostUsername = nextUsername("ghostrole");
        long ghostId = seedAccount("CASHIER", store, 1, ghostUsername);
        jdbcTemplate.update("UPDATE sys_user SET role_code = ? WHERE id = ?", "M02_GHOST_ROLE", ghostId);

        JsonNode missing = body(perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(loginBody(nextUsername("nobody"), DEFAULT_PASSWORD))));
        JsonNode wrongPassword = body(perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(loginBody(username, "WrongPass1"))));
        JsonNode disabled = body(perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(loginBody(username, DEFAULT_PASSWORD))));
        JsonNode ghostRole = body(perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(loginBody(ghostUsername, DEFAULT_PASSWORD))));

        assertThat(missing.path("code").asInt()).isEqualTo(4005);
        assertThat(wrongPassword.path("code").asInt()).isEqualTo(4005);
        assertThat(disabled.path("code").asInt()).isEqualTo(4005);
        assertThat(ghostRole.path("code").asInt()).as("角色未配置也必须 4005").isEqualTo(4005);
        String message = missing.path("message").asText();
        assertThat(wrongPassword.path("message").asText()).as("四种失败文案必须一致").isEqualTo(message);
        assertThat(disabled.path("message").asText()).as("四种失败文案必须一致").isEqualTo(message);
        assertThat(ghostRole.path("message").asText()).as("四种失败文案必须一致").isEqualTo(message);
        assertThat(message).isEqualTo("账号或密码错误");
    }

    @Test
    @DisplayName("账号 id 不存在：404（不是 4001、也不是 403）")
    void unknownIdIsNotFound() throws Exception {
        String hq = hqToken();
        assertCode(perform(put("/api/admin/accounts/99999999")
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateBody("不存在", "CASHIER", 1)), hq), 404);
        assertCode(perform(post("/api/admin/accounts/99999999/reset-password")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"newPassword\":\"Passw0rd1\"}"), hq), 404);
    }

    // ------------------------------------------------------------------ 工具

    private long seedStore() {
        String code = USER_PREFIX.toUpperCase() + (System.nanoTime() % 100_000) + (seq++);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, "
                + "deleted) VALUES (?, ?, '', '', 1, 0, 0)", code, "M02 测试门店 " + code);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, code);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        createdStores.add(id);
        return id;
    }

    private String nextUsername(String tag) {
        return USER_PREFIX + "_" + tag + "_" + (System.nanoTime() % 100_000) + (seq++);
    }

    /** 造账号：口令哈希从 manager01 复制（默认口令 Store@123），返回主键。 */
    private long seedAccount(String roleCode, long storeId, int status) {
        return seedAccount(roleCode, storeId, status, nextUsername(roleCode.toLowerCase()));
    }

    private long seedAccount(String roleCode, long storeId, int status, String username) {
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                        + "status, deleted) SELECT ?, password, 'M02 测试账号', '', ?, ?, ?, 0 FROM sys_user "
                        + "WHERE username = ?",
                username, roleCode, storeId, status, HASH_SOURCE_USER);
        return jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }

    private String seedAccountToken(String roleCode, long storeId) throws Exception {
        String username = nextUsername(roleCode.toLowerCase());
        seedAccount(roleCode, storeId, 1, username);
        return login(username, DEFAULT_PASSWORD);
    }

    private String hqToken() throws Exception {
        return login("admin", "Admin@123");
    }

    private String login(String username, String password) throws Exception {
        MockHttpServletResponse response = perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(loginBody(username, password)), null);
        JsonNode data = body(response).path("data");
        assertThat(data.isNull()).as("登录应成功: %s", response.getContentAsString(StandardCharsets.UTF_8)).isFalse();
        return data.path("token").asText();
    }

    private String loginBody(String username, String password) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("username", username);
        payload.put("password", password);
        return objectMapper.writeValueAsString(payload);
    }

    private String createBody(String username, String password, String roleCode) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("username", username);
        payload.put("password", password);
        payload.put("realName", "M02 新员工");
        payload.put("phone", "13700000000");
        payload.put("roleCode", roleCode);
        return objectMapper.writeValueAsString(payload);
    }

    private String updateBody(String realName, String roleCode, int status) throws Exception {
        Map<String, Object> payload = new HashMap<>();
        payload.put("realName", realName);
        payload.put("phone", "13700000001");
        payload.put("roleCode", roleCode);
        payload.put("status", status);
        return objectMapper.writeValueAsString(payload);
    }

    private MockHttpServletResponse create(String token, Long storeId, String body) throws Exception {
        String path = storeId == null ? "/api/admin/accounts" : "/api/admin/accounts?storeId=" + storeId;
        return perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body), token);
    }

    /** 不带令牌的请求（登录、未登录分支）。 */
    private MockHttpServletResponse perform(MockHttpServletRequestBuilder builder) throws Exception {
        return perform(builder, null);
    }

    private MockHttpServletResponse perform(MockHttpServletRequestBuilder builder, String token) throws Exception {
        if (token != null) {
            builder.header("Authorization", bearer(token));
        }
        return mockMvc.perform(builder).andReturn().getResponse();
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private JsonNode body(MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode okData(MockHttpServletRequestBuilder builder) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(builder).andReturn().getResponse();
        JsonNode root = body(response);
        assertThat(root.path("code").asInt()).as("期望成功，实际：%s", root).isZero();
        return root.path("data");
    }

    private void assertCode(MockHttpServletRequestBuilder builder, int expected) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(builder).andReturn().getResponse();
        JsonNode root = body(response);
        assertThat(root.path("code").asInt()).as("期望 %s，实际 HTTP %s body %s",
                expected, response.getStatus(), root).isEqualTo(expected);
    }

    private void assertCode(MockHttpServletResponse response, int expected) throws Exception {
        JsonNode root = body(response);
        assertThat(root.path("code").asInt()).as("期望 %s，实际 HTTP %s body %s",
                expected, response.getStatus(), root).isEqualTo(expected);
    }

    /** 普通（非锁定）读：固定 RR 读视图，对应 AccountService.update 开头的 requireAccount。 */
    private void plainSelect(Connection conn, long id) throws Exception {
        try (PreparedStatement ps = conn.prepareStatement("SELECT id FROM sys_user WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).as("账号 %s 应存在", id).isTrue();
            }
        }
    }

    /**
     * 修复后的守卫：{@code SELECT ... FOR UPDATE}（当前读 + 行锁）判定，再普通 UPDATE。
     * 与 {@code AccountService.update} 的守卫逐字对应。返回是否真的更新了行。
     */
    private boolean disableWithLockedGuard(Connection conn, long storeId, long id) throws Exception {
        List<Long> activeManagers = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT id FROM sys_user WHERE store_id = ? "
                + "AND role_code = 'MANAGER' AND status = 1 AND deleted = 0 FOR UPDATE")) {
            ps.setLong(1, storeId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    activeManagers.add(rs.getLong(1));
                }
            }
        }
        boolean hasOther = activeManagers.stream().anyMatch(other -> other != id);
        if (!hasOther) {
            return false;
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE sys_user SET status = 0 WHERE id = ? AND store_id = ?")) {
            ps.setLong(1, id);
            ps.setLong(2, storeId);
            return ps.executeUpdate() == 1;
        }
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }
}