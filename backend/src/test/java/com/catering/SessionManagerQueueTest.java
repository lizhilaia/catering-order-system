package com.catering;

import com.catering.config.PushProperties;
import com.catering.dto.MessageDTO;
import com.catering.push.PushSession;
import com.catering.push.SessionManager;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SessionManager} 的纯单元测试：不启 Spring，覆盖三条容易在真实连接上测不出来的规则。
 *
 * <ul>
 *   <li>队列有界：满了丢弃并计数（推送失败不重复补发）；</li>
 *   <li>单条发送失败：立即把该会话移出分组，同组其它会话继续收；</li>
 *   <li>门店没有会话时投递是空操作，不算错误。</li>
 * </ul>
 */
class SessionManagerQueueTest {

    private static final long STORE_ID = 100L;

    private SessionManager manager;

    @BeforeEach
    void setUp() {
        PushProperties properties = new PushProperties();
        properties.setQueueCapacity(1);
        manager = new SessionManager(properties, new ObjectMapper().registerModule(new JavaTimeModule()));
    }

    @Test
    @DisplayName("队列有界：执行器被堵住时，超出容量的广播被丢弃并计数")
    void queueFullDropsAndCounts() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        WebSocketSession blocking = session("blocking");
        doAnswer(invocation -> {
            entered.countDown();
            release.await(5, TimeUnit.SECONDS);
            return null;
        }).when(blocking).sendMessage(any());

        join(blocking);

        manager.sendToStore(STORE_ID, message(1L));
        assertThat(entered.await(5, TimeUnit.SECONDS)).as("执行器应已取走第一条").isTrue();
        manager.sendToStore(STORE_ID, message(2L));
        manager.sendToStore(STORE_ID, message(3L));
        manager.sendToStore(STORE_ID, message(4L));

        assertThat(manager.droppedCount()).as("容量 1：第三条与第四条被丢弃").isEqualTo(2);
        assertThat(manager.sessionCountOf(STORE_ID)).isEqualTo(1);
        release.countDown();
    }

    @Test
    @DisplayName("单条发送失败：立即移除该会话，同组其它会话继续收")
    void failedSendRemovesSessionAndOthersContinue() throws Exception {
        WebSocketSession bad = session("bad");
        doThrow(new IOException("broken pipe")).when(bad).sendMessage(any());
        WebSocketSession good = session("good");

        join(bad);
        join(good);
        assertThat(manager.sessionCountOf(STORE_ID)).isEqualTo(2);

        manager.sendToStore(STORE_ID, message(1L));

        long deadline = System.currentTimeMillis() + 3_000;
        while (manager.sessionCountOf(STORE_ID) > 1 && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertThat(manager.sessionCountOf(STORE_ID)).as("失败会话必须被移除").isEqualTo(1);
        assertThat(manager.sessionCount()).isEqualTo(1);
        verify(good, times(1)).sendMessage(any());
    }

    @Test
    @DisplayName("门店没有在线会话时投递是空操作，不抛异常也不计数")
    void unknownStoreIsNoop() {
        manager.sendToStore(999L, message(1L));
        assertThat(manager.droppedCount()).isZero();
        assertThat(manager.sessionCount()).isZero();
        assertThat(manager.groupCount()).isZero();
    }

    @Test
    @DisplayName("最后一个会话移除后分组与执行器一起清掉")
    void emptyGroupIsRemoved() {
        WebSocketSession session = session("only");
        PushSession pushSession = join(session);
        assertThat(manager.groupCount()).isEqualTo(1);

        manager.remove(pushSession.getId());

        assertThat(manager.sessionCount()).isZero();
        assertThat(manager.groupCount()).isZero();
        assertThat(manager.sessionCountOf(STORE_ID)).isZero();
    }

    private PushSession join(WebSocketSession session) {
        PushSession pushSession = manager.register(session);
        manager.authenticate(pushSession, 1L, STORE_ID);
        return pushSession;
    }

    private WebSocketSession session(String id) {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(id);
        when(session.isOpen()).thenReturn(true);
        return session;
    }

    private MessageDTO message(long tableId) {
        return MessageDTO.tableStatus(STORE_ID, tableId, 2, "已下单");
    }
}
