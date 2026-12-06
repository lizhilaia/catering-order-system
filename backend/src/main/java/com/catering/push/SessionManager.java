package com.catering.push;

import com.catering.config.PushProperties;
import com.catering.dto.MessageDTO;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 推送会话与门店分组。
 *
 * <h3>分组 key 的唯一来源</h3>
 * 只用 AUTH 阶段从<b>账号记录</b>读到的 storeId 建组；客户端在消息里带的 storeId 不参与分组，
 * 因此跨店不可能串消息。
 *
 * <h3>顺序保证</h3>
 * 每个门店分组一个<b>单线程</b>执行器：该店所有消息按提交顺序串行发送，同一订单的状态消息不会乱序，
 * 同一个 Session 也不会被并发写。鉴权回执与心跳回执走 {@link #send}，与广播共用同一把会话锁。
 *
 * <h3>失败处理（推送失败不重复补发）</h3>
 * 投递前判会话是否 open；单条发送失败立即把该会话移出分组并继续下一条，不重试；
 * 队列有界（默认 1000），满则丢弃整条广播并记 warn。执行器线程里<b>不做任何数据库访问</b>——
 * 消息体由调用线程组装好再投递。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SessionManager {

    private final PushProperties properties;
    private final ObjectMapper objectMapper;

    private final ConcurrentHashMap<String, PushSession> sessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, StoreGroup> groups = new ConcurrentHashMap<>();
    private final AtomicLong droppedMessages = new AtomicLong();

    /** 连接建立即登记（此时未鉴权，还没有分组），用于 AUTH 超时与统一清理。 */
    public PushSession register(WebSocketSession session) {
        PushSession pushSession = new PushSession(session);
        sessions.put(pushSession.getId(), pushSession);
        return pushSession;
    }

    public PushSession find(String sessionId) {
        return sessions.get(sessionId);
    }

    /** AUTH 通过：按账号门店加入分组。分组不存在时创建（带自己的单线程执行器）。 */
    public void authenticate(PushSession pushSession, Long userId, Long storeId) {
        pushSession.cancelAuthTimeout();
        pushSession.markAuthenticated(userId, storeId);
        groups.compute(storeId, (key, group) -> {
            StoreGroup target = group == null ? new StoreGroup(properties.getQueueCapacity(), key) : group;
            target.members.add(pushSession);
            return target;
        });
    }

    /** 移除会话；分组空了就把执行器关掉并删掉分组（会话与空分组都要清）。 */
    public void remove(String sessionId) {
        PushSession pushSession = sessions.remove(sessionId);
        if (pushSession == null) {
            return;
        }
        pushSession.cancelAuthTimeout();
        Long storeId = pushSession.getStoreId();
        if (storeId == null) {
            return;
        }
        groups.computeIfPresent(storeId, (key, group) -> {
            group.members.remove(pushSession);
            if (group.members.isEmpty()) {
                group.executor.shutdown();
                log.info("推送分组已清空并关闭 storeId={}", key);
                return null;
            }
            return group;
        });
    }

    public void close(PushSession pushSession, CloseStatus status) {
        pushSession.close(status);
        remove(pushSession.getId());
    }

    public void touch(PushSession pushSession) {
        pushSession.touch();
    }

    /** 单条直发：鉴权回执与心跳回执用。与广播共用会话锁，不会交错。 */
    public void send(PushSession pushSession, MessageDTO message) {
        String payload = serialize(message);
        if (payload == null) {
            return;
        }
        if (!sendRaw(pushSession, payload)) {
            remove(pushSession.getId());
        }
    }

    /** 向门店分组广播。门店没有在线会话时直接返回——这不是错误。 */
    public void sendToStore(Long storeId, MessageDTO message) {
        if (storeId == null || message == null) {
            log.warn("推送缺少 storeId 或消息体，已丢弃");
            return;
        }
        StoreGroup group = groups.get(storeId);
        if (group == null) {
            return;
        }
        String payload = serialize(message);
        if (payload == null) {
            return;
        }
        try {
            group.executor.execute(() -> deliver(group, storeId, payload));
        } catch (RejectedExecutionException e) {
            // 队列满或分组正在关闭：整条广播丢弃，不重试（补偿属 I-10）
            droppedMessages.incrementAndGet();
            log.warn("推送队列已满或分组已关闭，丢弃 type={} storeId={} 累计丢弃={}",
                    message.getType(), storeId, droppedMessages.get());
        }
    }

    /** 扫描空闲超时的已鉴权会话，关闭并清理；未鉴权会话由 AUTH 超时任务负责。 */
    public int sweepIdle(long idleTimeoutMillis) {
        long now = System.currentTimeMillis();
        int closed = 0;
        for (PushSession pushSession : List.copyOf(sessions.values())) {
            if (!pushSession.isAuthenticated()) {
                continue;
            }
            long idle = now - pushSession.getLastSeen();
            if (idle > idleTimeoutMillis) {
                log.warn("推送会话空闲超时，关闭并清理 sessionId={} userId={} storeId={} idleMs={}",
                        pushSession.getId(), pushSession.getUserId(), pushSession.getStoreId(), idle);
                close(pushSession, new CloseStatus(1001, "IDLE_TIMEOUT"));
                closed++;
            }
        }
        return closed;
    }

    public int sessionCount() {
        return sessions.size();
    }

    public int groupCount() {
        return groups.size();
    }

    public int sessionCountOf(Long storeId) {
        StoreGroup group = storeId == null ? null : groups.get(storeId);
        return group == null ? 0 : group.members.size();
    }

    public long droppedCount() {
        return droppedMessages.get();
    }

    private void deliver(StoreGroup group, Long storeId, String payload) {
        for (PushSession pushSession : List.copyOf(group.members)) {
            if (!group.members.contains(pushSession)) {
                continue;
            }
            if (!pushSession.isOpen()) {
                remove(pushSession.getId());
                continue;
            }
            if (!sendRaw(pushSession, payload)) {
                log.warn("推送发送失败，移除该会话且不重试 storeId={} sessionId={}", storeId, pushSession.getId());
                remove(pushSession.getId());
            }
        }
    }

    private boolean sendRaw(PushSession pushSession, String payload) {
        WebSocketSession session = pushSession.getSession();
        synchronized (session) {
            if (!session.isOpen()) {
                return false;
            }
            try {
                session.sendMessage(new TextMessage(payload));
                return true;
            } catch (Exception e) {
                log.warn("推送写入失败 sessionId={} storeId={} err={}",
                        pushSession.getId(), pushSession.getStoreId(), e.toString());
                return false;
            }
        }
    }

    private String serialize(MessageDTO message) {
        try {
            return objectMapper.writeValueAsString(message);
        } catch (Exception e) {
            log.warn("推送消息序列化失败 type={} err={}",
                    message == null ? null : message.getType(), e.toString());
            return null;
        }
    }

    /** 一个门店分组：成员集合 + 单线程有界队列执行器。 */
    private static final class StoreGroup {

        private final Set<PushSession> members = ConcurrentHashMap.newKeySet();
        private final ThreadPoolExecutor executor;

        private StoreGroup(int queueCapacity, Long storeId) {
            ThreadFactory factory = runnable -> {
                Thread thread = new Thread(runnable, "push-store-" + storeId);
                thread.setDaemon(true);
                return thread;
            };
            this.executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(Math.max(1, queueCapacity)), factory,
                    new ThreadPoolExecutor.AbortPolicy());
        }
    }
}
