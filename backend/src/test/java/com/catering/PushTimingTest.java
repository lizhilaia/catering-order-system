package com.catering;

import com.catering.push.SessionManager;
import com.catering.security.JwtUtil;
import com.catering.security.LoginUser;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * I-08 验收 3（契约侧）：心跳与空闲清理。
 *
 * <p>生产默认是 30s 心跳 / 60s 判死 / 10s 扫描，本类用 {@code @SpringBootTest(properties=...)} 把它们缩短
 * （2s / 1s / 300ms）以便秒级跑完；<b>默认值本身由 {@code PushChannelTest.defaultPropertiesMatchTaskBook} 锁住</b>，
 * dev 实测再按真实 5s/60s 跑一遍。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "push.container-limits=true",
        "push.auth-timeout-seconds=2",
        "push.heartbeat-seconds=1",
        "push.idle-timeout-seconds=2",
        "push.sweep-interval-ms=300"
})
@ActiveProfiles("test")
class PushTimingTest {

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
    private SessionManager sessionManager;

    private final List<Long> createdStores = new ArrayList<>();
    private final List<Long> createdUsers = new ArrayList<>();
    private final List<Client> clients = new ArrayList<>();
    private long storeId;
    private String token;

    @BeforeEach
    void setUp() {
        String code = "S08T" + (System.nanoTime() % 100_000);
        jdbcTemplate.update("DELETE FROM store WHERE store_code = ?", code);
        jdbcTemplate.update("INSERT INTO store (store_code, store_name, address, phone, business_status, store_id, "
                + "deleted) VALUES (?, 'I08 心跳测试店', '', '', 1, 0, 0)", code);
        storeId = jdbcTemplate.queryForObject("SELECT id FROM store WHERE store_code = ?", Long.class, code);
        jdbcTemplate.update("UPDATE store SET store_id = ? WHERE id = ?", storeId, storeId);
        createdStores.add(storeId);

        String username = "m08t_" + storeId + "_" + (System.nanoTime() % 100_000);
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, phone, role_code, store_id, "
                + "status, deleted) SELECT ?, password, 'I08 店长', '', 'MANAGER', ?, 1, 0 FROM sys_user "
                + "WHERE username = 'manager01'", username, storeId);
        long userId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        createdUsers.add(userId);
        LoginUser user = userService.loadByUserId(userId);
        token = jwtUtil.generate(user);
    }

    @AfterEach
    void tearDown() {
        clients.forEach(Client::close);
        clients.clear();
        for (Long userId : createdUsers) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        for (Long id : createdStores) {
            jdbcTemplate.update("DELETE FROM store WHERE id = ?", id);
        }
    }

    @Test
    @DisplayName("空闲超时的会话被关闭并清理：会话与空分组都要清")
    void idleSessionIsClosedAndGroupCleaned() throws Exception {
        Client client = authenticated();
        assertThat(sessionManager.sessionCountOf(storeId)).isEqualTo(1);
        assertThat(sessionManager.groupCount()).isGreaterThanOrEqualTo(1);

        assertThat(client.awaitClose(8_000)).as("空闲 2s 后应被清理").isTrue();
        assertThat(client.closeStatus.get().getCode()).isEqualTo(1001);
        assertThat(client.closeStatus.get().getReason()).contains("IDLE_TIMEOUT");

        long deadline = System.currentTimeMillis() + 3_000;
        while ((sessionManager.sessionCount() > 0 || sessionManager.groupCount() > 0)
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        assertThat(sessionManager.sessionCount()).as("会话必须清干净").isZero();
        assertThat(sessionManager.groupCount()).as("空分组必须删掉").isZero();
    }

    @Test
    @DisplayName("按时心跳的会话不会被判死；停掉心跳后才会被清理")
    void heartbeatKeepsSessionAlive() throws Exception {
        Client client = authenticated();

        long until = System.currentTimeMillis() + 4_000;
        int pongs = 0;
        while (System.currentTimeMillis() < until) {
            client.send(objectMapper.writeValueAsString(Map.of(
                    "type", "HEARTBEAT", "storeId", storeId, "bizId", "c", "timestamp", System.currentTimeMillis())));
            JsonNode pong = client.awaitMessage(1_000);
            if (pong != null && "HEARTBEAT".equals(pong.get("type").asText())) {
                pongs++;
            }
            Thread.sleep(500);
        }
        assertThat(pongs).as("心跳必须双向有回包").isGreaterThanOrEqualTo(3);
        assertThat(client.closeLatch.getCount()).as("按时心跳的会话不应被关闭").isEqualTo(1);

        assertThat(client.awaitClose(8_000)).as("停掉心跳后应被清理").isTrue();
    }

    // ------------------------------------------------------------------ 工具

    private Client authenticated() throws Exception {
        Client client = new Client();
        WebSocketSession session = new StandardWebSocketClient()
                .execute(client, "ws://localhost:" + port + "/ws/push")
                .get(5, TimeUnit.SECONDS);
        client.session = session;
        clients.add(client);
        client.send(objectMapper.writeValueAsString(Map.of(
                "type", "AUTH", "storeId", storeId, "bizId", "0", "timestamp", System.currentTimeMillis(),
                "token", token)));
        JsonNode receipt = client.awaitMessage(3_000);
        assertThat(receipt).as("AUTH 应成功").isNotNull();
        assertThat(receipt.get("accepted").asBoolean()).isTrue();
        return client;
    }

    private final class Client extends TextWebSocketHandler {

        private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        private final CountDownLatch closeLatch = new CountDownLatch(1);
        private final AtomicReference<CloseStatus> closeStatus = new AtomicReference<>();
        private volatile WebSocketSession session;

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) {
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
            return raw == null ? null : objectMapper.readTree(raw);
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
                // 收尾，忽略
            }
        }
    }
}
