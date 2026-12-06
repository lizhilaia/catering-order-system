package com.catering;

import com.catering.common.OrderStatus;
import com.catering.config.PushProperties;
import com.catering.entity.BizOrder;
import com.catering.push.SessionManager;
import com.catering.security.JwtUtil;
import com.catering.security.LoginUser;
import com.catering.service.PushService;
import com.catering.service.UserService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * I-08 推送通道契约测试：真实起一个内嵌端口，用 {@link StandardWebSocketClient} 连真端点 {@code /ws/push}。
 *
 * <p>跑在 catering_order_test，不依赖浏览器；<b>不依赖 Redis</b>——推送侧的断言都用
 * {@link PushService} 直接投递（订单与明细用 SQL 铺），只有「真实下单 + 推送失败不影响下单」
 * 那一类用例需要 Redis，放在 {@code PushFailureIsolationTest}。
 *
 * <p>默认参数（5s / 30s / 60s）在本类里真实生效：未 AUTH 的用例会真的等 5 秒。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "push.container-limits=true")
@ActiveProfiles("test")
class PushChannelTest {

    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
    private static final DateTimeFormatter DB_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final AtomicInteger ORDER_SEQ = new AtomicInteger();

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JwtUtil jwtUtil;

    @Autowired
    private UserService userService;

    @Autowired
    private PushService pushService;

    @Autowired
    private SessionManager sessionManager;

    @Autowired
    private PushProperties properties;

    private final List<Long> createdStores = new ArrayList<>();
    private final List<Long> createdUsers = new ArrayList<>();
    private final List<Client> clients = new ArrayList<>();
    private long storeA;
    private long storeB;
    private String tokenA;
    private String tokenB;
    private String hqToken;
    private String guestToken;

    @BeforeEach
    void setUp() throws Exception {
        storeA = seedStore("S08A" + (System.nanoTime() % 100_000));
        storeB = seedStore("S08B" + (System.nanoTime() % 100_000));
        tokenA = managerToken(storeA);
        tokenB = managerToken(storeB);
        hqToken = tokenOf(userIdOf("admin"));
        guestToken = jwtUtil.generateGuest(storeA, 1L);
    }

    @AfterEach
    void tearDown() {
        clients.forEach(Client::close);
        clients.clear();
        for (Long userId : createdUsers) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        for (Long storeId : createdStores) {
            jdbcTemplate.update("DELETE FROM order_item WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM biz_order WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM store WHERE id = ?", storeId);
        }
    }

    // ------------------------------------------------------------------ 默认配置

    @Test
    @DisplayName("默认配置值锁死：5s AUTH 超时 / 30s 心跳 / 60s 判死 / 10s 扫描 / 1000 队列 / 64KB")
    void defaultPropertiesMatchTaskBook() {
        assertThat(properties.getAuthTimeoutSeconds()).isEqualTo(5);
        assertThat(properties.getHeartbeatSeconds()).isEqualTo(30);
        assertThat(properties.getIdleTimeoutSeconds()).isEqualTo(60);
        assertThat(properties.getSweepIntervalMs()).isEqualTo(10_000L);
        assertThat(properties.getQueueCapacity()).isEqualTo(1000);
        assertThat(properties.getMaxTextBytes()).isEqualTo(64 * 1024);
    }

    // ------------------------------------------------------------------ 验收 2：未 AUTH 5 秒内关闭

    @Test
    @DisplayName("未 AUTH 的连接被服务端主动关闭（默认 5s 超时）")
    void unauthenticatedConnectionIsClosedWithinFiveSeconds() throws Exception {
        Client client = connect();
        long started = System.currentTimeMillis();
        assertThat(client.awaitClose(8_000))
                .as("未 AUTH 的连接必须在 5 秒超时后被关闭")
                .isTrue();
        long elapsed = System.currentTimeMillis() - started;
        assertThat(elapsed).as("关闭不应早于超时时间").isGreaterThanOrEqualTo(4_500L);
        assertThat(client.closeStatus.get().getCode()).isEqualTo(1008);
        assertThat(client.closeStatus.get().getReason()).contains("AUTH_TIMEOUT");
        assertThat(client.messages).as("未鉴权连接不应收到任何消息").isEmpty();
    }

    @Test
    @DisplayName("未鉴权会话收到非 AUTH 消息：忽略并继续等 AUTH，随后 AUTH 仍可成功")
    void nonAuthMessageBeforeAuthIsIgnored() throws Exception {
        Client client = connect();
        client.send(objectMapper.writeValueAsString(Map.of(
                "type", "NEW_ORDER", "storeId", storeA, "bizId", "S001202612040001", "timestamp", System.currentTimeMillis())));
        assertThat(client.awaitMessage(1_000)).as("未鉴权会话不应收到回执").isNull();
        assertThat(client.closeLatch.getCount()).as("连接不应被关闭").isEqualTo(1);

        client.send(authJson(tokenA, storeA));
        JsonNode receipt = client.awaitMessage(3_000);
        assertThat(receipt).isNotNull();
        assertThat(receipt.get("type").asText()).isEqualTo("AUTH");
        assertThat(receipt.get("accepted").asBoolean()).isTrue();
        assertThat(receipt.get("storeId").asLong()).isEqualTo(storeA);
    }

    // ------------------------------------------------------------------ AUTH 失败分支

    @Test
    @DisplayName("AUTH 失败分支：无效令牌 / 访客令牌 / 总部账号 / 门店不一致 / 缺字段，一律回执后关闭")
    void authFailuresAreRejectedAndClosed() throws Exception {
        List<Map<String, Object>> cases = List.of(
                Map.of("name", "无效令牌", "token", "not-a-jwt", "storeId", storeA),
                Map.of("name", "访客令牌", "token", guestToken, "storeId", storeA),
                Map.of("name", "总部账号", "token", hqToken, "storeId", 0L),
                Map.of("name", "门店不一致", "token", tokenA, "storeId", storeB));

        for (Map<String, Object> item : cases) {
            Client client = connect();
            client.send(authJson((String) item.get("token"), ((Number) item.get("storeId")).longValue()));
            JsonNode receipt = client.awaitMessage(3_000);
            assertThat(receipt).as("%s 应收到失败回执", item.get("name")).isNotNull();
            assertThat(receipt.get("accepted").asBoolean()).as("%s 应被拒绝", item.get("name")).isFalse();
            assertThat(receipt.get("reason").asText()).as("%s 应带原因", item.get("name")).isNotBlank();
            assertThat(receipt.has("token")).as("回执绝不能带令牌").isFalse();
            assertThat(client.awaitClose(3_000)).as("%s 应被关闭", item.get("name")).isTrue();
            assertThat(client.closeStatus.get().getCode()).isEqualTo(1008);
        }

        // 缺 token / 缺 storeId
        Client noToken = connect();
        noToken.send(objectMapper.writeValueAsString(Map.of("type", "AUTH", "storeId", storeA, "timestamp", 1L)));
        assertThat(noToken.awaitMessage(3_000).get("accepted").asBoolean()).isFalse();
        assertThat(noToken.awaitClose(3_000)).isTrue();

        Client noStore = connect();
        noStore.send(objectMapper.writeValueAsString(Map.of("type", "AUTH", "token", tokenA, "timestamp", 1L)));
        assertThat(noStore.awaitMessage(3_000).get("accepted").asBoolean()).isFalse();
        assertThat(noStore.awaitClose(3_000)).isTrue();
    }

    @Test
    @DisplayName("非法 JSON 与超长消息：关闭连接")
    void badJsonAndOversizedMessageCloseConnection() throws Exception {
        Client badJson = connect();
        badJson.send("{这不是 JSON");
        assertThat(badJson.awaitClose(3_000)).as("非法 JSON 应关闭连接").isTrue();
        assertThat(badJson.closeStatus.get().getCode()).isEqualTo(1003);

        Client oversized = connect();
        oversized.send("x".repeat(properties.getMaxTextBytes() + 1));
        assertThat(oversized.awaitClose(5_000)).as("超长消息应关闭连接").isTrue();
    }

    @Test
    @DisplayName("超长判定按 UTF-8 字节：3 万中文字符（9 万字节）字符数未到 64K 也必须关闭")
    void oversizedMessageIsMeasuredInBytes() throws Exception {
        String payload = "测".repeat(30_000);
        assertThat(payload.length()).as("字符数必须小于上限，否则测不到单位错配")
                .isLessThan(properties.getMaxTextBytes());
        assertThat(payload.getBytes(StandardCharsets.UTF_8).length).as("字节数必须大于上限")
                .isGreaterThan(properties.getMaxTextBytes());

        Client client = connect();
        client.send(payload);
        assertThat(client.awaitClose(5_000)).as("按字节判定应关闭连接").isTrue();
        assertThat(client.closeStatus.get().getCode()).as("关闭码应为 1009").isEqualTo(1009);
        assertThat(client.closeStatus.get().getReason()).contains("MESSAGE_TOO_LARGE");
    }

    @Test
    @DisplayName("已鉴权会话再次收到 AUTH：立即关闭（防换店 / 会话劫持）")
    void secondAuthClosesConnection() throws Exception {
        Client client = authenticated(storeA, tokenA);
        client.send(authJson(tokenB, storeB));
        assertThat(client.awaitClose(3_000)).isTrue();
        assertThat(client.closeStatus.get().getCode()).isEqualTo(1008);
        assertThat(client.closeStatus.get().getReason()).contains("DUPLICATE_AUTH");
    }

    // ------------------------------------------------------------------ 心跳双向

    @Test
    @DisplayName("心跳双向：客户端发 HEARTBEAT，服务端立即回一条（带服务端 timestamp 与会话 id）")
    void heartbeatIsAnswered() throws Exception {
        Client client = authenticated(storeA, tokenA);
        client.send(objectMapper.writeValueAsString(Map.of(
                "type", "HEARTBEAT", "storeId", storeA, "bizId", "client-1", "timestamp", System.currentTimeMillis())));

        JsonNode pong = client.awaitMessage(3_000);
        assertThat(pong).isNotNull();
        assertThat(pong.get("type").asText()).isEqualTo("HEARTBEAT");
        assertThat(pong.get("storeId").asLong()).isEqualTo(storeA);
        assertThat(pong.get("bizId").asText()).isNotBlank();
        assertThat(pong.get("timestamp").asLong()).isPositive();
    }

    // ------------------------------------------------------------------ 验收 1：跨店隔离

    @Test
    @DisplayName("跨店隔离：A 店的 NEW_ORDER 只到 A 店会话，B 店收不到")
    void orderPushReachesOwnStoreOnly() throws Exception {
        Client clientA = authenticated(storeA, tokenA);
        Client clientB = authenticated(storeB, tokenB);
        String orderNo = seedOrderWithItems(storeA, "A01", "宫保鸡丁", "微辣", 2, "30.00");

        pushService.pushNewOrder(orderOf(orderNo));

        JsonNode pushed = clientA.awaitMessage(5_000);
        assertThat(pushed).as("A 店应收到 NEW_ORDER").isNotNull();
        assertThat(pushed.get("type").asText()).isEqualTo("NEW_ORDER");
        assertThat(pushed.get("storeId").asLong()).isEqualTo(storeA);
        assertThat(pushed.get("bizId").asText()).isEqualTo(orderNo);
        assertThat(pushed.get("timestamp").asLong()).isPositive();
        assertThat(pushed.get("orderNo").asText()).isEqualTo(orderNo);
        assertThat(pushed.get("tableNo").asText()).isEqualTo("A01");
        assertThat(pushed.get("createdAt").asText()).isNotBlank();
        assertThat(pushed.get("items")).hasSize(1);
        assertThat(pushed.get("items").get(0).get("dishName").asText()).isEqualTo("宫保鸡丁");
        assertThat(pushed.get("items").get(0).get("skuName").asText()).isEqualTo("微辣");
        assertThat(pushed.get("items").get(0).get("quantity").asInt()).isEqualTo(2);
        assertThat(pushed.get("items").get(0).get("amount").decimalValue()).isEqualByComparingTo("30.00");

        assertThat(clientB.awaitMessage(1_500)).as("B 店绝不能收到 A 店的订单").isNull();
    }

    // ------------------------------------------------------------------ 顺序保证

    @Test
    @DisplayName("同一订单的状态消息按提交顺序到达（单线程分组执行器）")
    void statusMessagesArriveInSubmittedOrder() throws Exception {
        Client client = authenticated(storeA, tokenA);
        String orderNo = seedOrderWithItems(storeA, "A02", "鱼香肉丝", "默认", 1, "10.00");

        pushService.pushOrderStatus(storeA, orderNo, 0, 1);
        pushService.pushOrderStatus(storeA, orderNo, 1, 2);
        pushService.pushOrderStatus(storeA, orderNo, 2, 3);

        List<String> received = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            JsonNode message = client.awaitMessage(5_000);
            assertThat(message).as("第 %d 条状态消息应到达", i + 1).isNotNull();
            assertThat(message.get("type").asText()).isEqualTo("ORDER_STATUS");
            assertThat(message.get("bizId").asText()).isEqualTo(orderNo);
            received.add(message.get("oldStatus").asInt() + "->" + message.get("newStatus").asInt());
        }
        assertThat(received).containsExactly("0->1", "1->2", "2->3");

        JsonNode last = client.lastMessage;
        assertThat(last.get("newStatusLabel").asText()).isEqualTo(OrderStatus.SETTLED.getLabel());
    }

    @Test
    @DisplayName("TABLE_STATUS 与 ORDER_CANCEL 四个必带字段齐全，标签来自既有枚举")
    void tableStatusAndCancelCarryRequiredFields() throws Exception {
        Client client = authenticated(storeA, tokenA);
        long tableId = seedTable(storeA, "A03", 2);

        pushService.pushTableStatus(storeA, tableId, 2);
        pushService.pushOrderCancel(storeA, "S001202612049999", "顾客主动取消");

        JsonNode table = client.awaitMessage(5_000);
        assertThat(table.get("type").asText()).isEqualTo("TABLE_STATUS");
        assertThat(table.get("storeId").asLong()).isEqualTo(storeA);
        assertThat(table.get("bizId").asText()).isEqualTo(String.valueOf(tableId));
        assertThat(table.get("tableId").asLong()).isEqualTo(tableId);
        assertThat(table.get("status").asInt()).isEqualTo(2);
        assertThat(table.get("statusLabel").asText()).isEqualTo("已下单");
        assertThat(table.get("timestamp").asLong()).isPositive();

        JsonNode cancel = client.awaitMessage(5_000);
        assertThat(cancel.get("type").asText()).isEqualTo("ORDER_CANCEL");
        assertThat(cancel.get("orderNo").asText()).isEqualTo("S001202612049999");
        assertThat(cancel.get("reason").asText()).isEqualTo("顾客主动取消");
    }

    @Test
    @DisplayName("目标会话已断开：同组存活会话照收，断开的会话被清出分组")
    void deadSessionIsCleanedAndOthersStillReceive() throws Exception {
        Client alive = authenticated(storeA, tokenA);
        Client dead = authenticated(storeA, tokenA);
        dead.close();

        pushService.pushTableStatus(storeA, 1L, 2);

        assertThat(alive.awaitMessage(5_000)).as("同组存活会话应收到").isNotNull();
        long deadline = System.currentTimeMillis() + 5_000;
        while (sessionManager.sessionCountOf(storeA) > 1 && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        assertThat(sessionManager.sessionCountOf(storeA))
                .as("断开的会话必须被清出分组（连接关闭或发送失败任一路径）")
                .isEqualTo(1);
    }

    // ------------------------------------------------------------------ 工具

    private Client connect() throws Exception {
        Client client = new Client();
        WebSocketSession session = new StandardWebSocketClient()
                .execute(client, "ws://localhost:" + port + "/ws/push")
                .get(5, TimeUnit.SECONDS);
        client.session = session;
        clients.add(client);
        return client;
    }

    private Client authenticated(long storeId, String token) throws Exception {
        Client client = connect();
        client.send(authJson(token, storeId));
        JsonNode receipt = client.awaitMessage(3_000);
        assertThat(receipt).as("AUTH 应成功").isNotNull();
        assertThat(receipt.get("accepted").asBoolean()).isTrue();
        return client;
    }

    private String authJson(String token, long storeId) throws Exception {
        return objectMapper.writeValueAsString(Map.of(
                "type", "AUTH", "storeId", storeId, "bizId", "0", "timestamp", System.currentTimeMillis(),
                "token", token));
    }

    private long seedStore(String code) {
        jdbcTemplate.update("DELETE FROM store WHERE store_code = ?", code);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, "
                + "deleted) VALUES (?, 'I08 测试店', '', '', 1, 0, 0)", code);
        Long id = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, code);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", id, id);
        createdStores.add(id);
        return id;
    }

    private long seedTable(long storeId, String tableNo, int status) {
        jdbcTemplate.update("INSERT INTO dining_table (store_id, table_no, area, status, seats, deleted) "
                + "VALUES (?, ?, '测试区', ?, 4, 0)", storeId, tableNo, status);
        return jdbcTemplate.queryForObject("SELECT id FROM dining_table WHERE store_id = ? AND table_no = ? "
                + "AND deleted = 0", Long.class, storeId, tableNo);
    }

    private String seedOrderWithItems(long storeId, String tableNo, String dishName, String skuName,
                                      int quantity, String amount) {
        long tableId = seedTable(storeId, tableNo, 2);
        LocalDateTime now = LocalDateTime.now();
        String orderNo = "S08" + now.format(DAY) + String.format("%04d", ORDER_SEQ.incrementAndGet());
        jdbcTemplate.update("INSERT INTO biz_order (order_no, store_id, table_id, table_no, source, status, "
                        + "guest_count, total_amount, discount_amount, pay_amount, remark, idempotent_key, "
                        + "created_at, updated_at, deleted) VALUES (?, ?, ?, ?, 1, 0, 2, ?, 0.00, ?, '', ?, ?, ?, 0)",
                orderNo, storeId, tableId, tableNo, amount, amount, "it-" + orderNo,
                now.format(DB_TIME), now.format(DB_TIME));
        Long orderId = jdbcTemplate.queryForObject("SELECT id FROM biz_order WHERE order_no = ?", Long.class, orderNo);
        jdbcTemplate.update("INSERT INTO order_item (store_id, order_id, order_no, dish_id, dish_name, sku_id, "
                        + "sku_name, price, quantity, amount, remark, status, created_at, updated_at, deleted) "
                        + "VALUES (?, ?, ?, 1, ?, 0, ?, ?, ?, ?, '', 0, NOW(), NOW(), 0)",
                storeId, orderId, orderNo, dishName, skuName, new BigDecimal("15.00"), quantity,
                new BigDecimal(amount));
        return orderNo;
    }

    private BizOrder orderOf(String orderNo) {
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT id, store_id, table_no, DATE_FORMAT(created_at, '%Y-%m-%d %H:%i:%s') AS created_at "
                        + "FROM biz_order WHERE order_no = ?", orderNo);
        BizOrder order = new BizOrder();
        order.setId(((Number) row.get("id")).longValue());
        order.setOrderNo(orderNo);
        order.setStoreId(((Number) row.get("store_id")).longValue());
        order.setTableNo((String) row.get("table_no"));
        order.setCreatedAt(LocalDateTime.parse(String.valueOf(row.get("created_at")).replace(' ', 'T')));
        return order;
    }

    private long userIdOf(String username) {
        return jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }

    /** 为指定门店造一个店长账号：口令哈希从 manager01 复制，测试库里不出现明文口令。 */
    private String managerToken(long storeId) {
        String username = "m08_" + storeId + "_" + (System.nanoTime() % 100_000);
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                + "status, deleted) SELECT ?, password, 'I08 店长', '', 'MANAGER', ?, 1, 0 FROM sys_user "
                + "WHERE username = 'manager01'", username, storeId);
        long userId = userIdOf(username);
        createdUsers.add(userId);
        return tokenOf(userId);
    }

    private String tokenOf(long userId) {
        LoginUser user = userService.loadByUserId(userId);
        return jwtUtil.generate(user);
    }

    /** 测试客户端：收消息进队列，断开时记状态并放闸。 */
    private final class Client extends TextWebSocketHandler {

        private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        private final CountDownLatch closeLatch = new CountDownLatch(1);
        private final AtomicReference<CloseStatus> closeStatus = new AtomicReference<>();
        private volatile WebSocketSession session;
        private volatile JsonNode lastMessage;

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
            messages.add(message.getPayload());
        }

        @Override
        public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
            closeStatus.set(status);
            closeLatch.countDown();
        }

        void send(String payload) throws Exception {
            session.sendMessage(new TextMessage(payload));
        }

        JsonNode awaitMessage(long timeoutMillis) throws Exception {
            String raw = messages.poll(timeoutMillis, TimeUnit.MILLISECONDS);
            if (raw == null) {
                return null;
            }
            lastMessage = objectMapper.readTree(raw);
            return lastMessage;
        }

        boolean awaitClose(long timeoutMillis) throws InterruptedException {
            return closeLatch.await(timeoutMillis, TimeUnit.MILLISECONDS);
        }

        void close() {
            try {
                if (session != null && session.isOpen()) {
                    session.close();
                }
            } catch (Exception ignored) {
                // 测试收尾，关闭失败无所谓
            }
        }
    }
}
