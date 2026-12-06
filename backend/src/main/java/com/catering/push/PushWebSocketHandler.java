package com.catering.push;

import com.catering.common.BizException;
import com.catering.common.PushMessageType;
import com.catering.config.PushProperties;
import com.catering.dto.MessageDTO;
import com.catering.security.JwtUtil;
import com.catering.security.LoginUser;
import com.catering.service.UserService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

/**
 * 推送通道的 WebSocket 端点（{@code /ws/push}）。
 *
 * <h3>为什么鉴权不在握手</h3>
 * {@code AuthenticationFilter} 只注册在 {@code /api/*}，握手请求不经过它；浏览器 WebSocket 也带不了
 * 自定义请求头。所以本端点<b>握手不校验令牌</b>，鉴权全部放在 AUTH 消息里，
 * 并且<b>不</b>把 {@code /ws/push} 登记进 {@code PUBLIC_ENDPOINTS}——它不是 HTTP 公开端点。
 *
 * <h3>时序</h3>
 * 连接 → 立刻挂 {@code authTimeoutSeconds}（默认 5s）的超时任务 → 收到 AUTH 才算鉴权：
 * <ul>
 *   <li>成功：取消超时任务 → 按<b>账号记录</b>的 storeId 入组 → 回 {@code AUTH accepted=true}；</li>
 *   <li>失败（令牌无效/过期、账号停用、访客令牌、总部账号、门店不一致、缺字段）：回 {@code accepted=false} + 原因后立即关闭；</li>
 *   <li>超时：服务端主动关闭（1008 AUTH_TIMEOUT）。</li>
 * </ul>
 *
 * <h3>已鉴权会话的规矩</h3>
 * 再收到 AUTH 立即关闭（防换店 / 会话劫持）；HEARTBEAT 立即回一条（双向心跳）；其余类型只可能来自服务端，
 * 客户端发来一律忽略并记 warn。未鉴权会话收到非 AUTH 消息：忽略，继续等 AUTH。
 *
 * <h3>日志口径</h3>
 * 只打 sessionId / userId / storeId / 结果与原因，<b>绝不打印令牌原文</b>。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PushWebSocketHandler extends TextWebSocketHandler {

    private static final CloseStatus AUTH_FAILED = new CloseStatus(1008, "AUTH_FAILED");
    private static final CloseStatus AUTH_TIMEOUT = new CloseStatus(1008, "AUTH_TIMEOUT");
    private static final CloseStatus DUPLICATE_AUTH = new CloseStatus(1008, "DUPLICATE_AUTH");
    private static final CloseStatus BAD_MESSAGE = new CloseStatus(1003, "BAD_MESSAGE");
    private static final CloseStatus MESSAGE_TOO_LARGE = new CloseStatus(1009, "MESSAGE_TOO_LARGE");
    private static final CloseStatus TRANSPORT_ERROR = new CloseStatus(1011, "TRANSPORT_ERROR");

    private final SessionManager sessions;
    private final JwtUtil jwtUtil;
    private final UserService userService;
    private final PushProperties properties;
    private final TaskScheduler taskScheduler;
    private final ObjectMapper objectMapper;

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        PushSession pushSession = sessions.register(session);
        pushSession.setAuthTimeout(taskScheduler.schedule(
                () -> onAuthTimeout(pushSession),
                Instant.now().plusSeconds(properties.getAuthTimeoutSeconds())));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        PushSession pushSession = sessions.find(session.getId());
        if (pushSession == null) {
            closeQuietly(session, AUTH_FAILED);
            return;
        }
        String payload = message.getPayload();
        // 上限按 UTF-8 字节算：push.max-text-bytes、README 7.15 与容器缓冲都是字节口径。
        // 用 String.length() 比是字符数，一个中文字符占 3 字节，会放过将近 3 倍的体积。
        int payloadBytes = payload.getBytes(StandardCharsets.UTF_8).length;
        if (payloadBytes > properties.getMaxTextBytes()) {
            log.warn("WS 消息超长，关闭连接 sessionId={} 字节={} 上限={}",
                    pushSession.getId(), payloadBytes, properties.getMaxTextBytes());
            sessions.close(pushSession, MESSAGE_TOO_LARGE);
            return;
        }

        JsonNode node;
        try {
            node = objectMapper.readTree(payload);
        } catch (Exception e) {
            log.warn("WS 非法 JSON，关闭连接 sessionId={} err={}", pushSession.getId(), e.toString());
            sessions.close(pushSession, BAD_MESSAGE);
            return;
        }

        JsonNode typeNode = node.get("type");
        PushMessageType type = typeNode == null ? null : PushMessageType.of(typeNode.asText());
        if (type == null) {
            String raw = typeNode == null ? "缺失" : typeNode.asText();
            if (pushSession.isAuthenticated()) {
                log.warn("WS 收到未知 type={}，忽略 sessionId={}", raw, pushSession.getId());
            } else {
                log.warn("未鉴权会话收到非 AUTH 消息（type={}），忽略并继续等待 AUTH sessionId={}", raw, pushSession.getId());
            }
            return;
        }

        MessageDTO inbound;
        try {
            inbound = objectMapper.treeToValue(node, MessageDTO.class);
        } catch (Exception e) {
            log.warn("WS 消息体不合法，关闭连接 sessionId={} type={} err={}", pushSession.getId(), type, e.toString());
            sessions.close(pushSession, BAD_MESSAGE);
            return;
        }

        if (!pushSession.isAuthenticated()) {
            if (type != PushMessageType.AUTH) {
                log.warn("未鉴权会话收到 {}，忽略并继续等待 AUTH sessionId={}", type, pushSession.getId());
                return;
            }
            handleAuth(pushSession, inbound);
            return;
        }

        sessions.touch(pushSession);
        switch (type) {
            case AUTH -> {
                log.warn("已鉴权会话再次收到 AUTH，立即关闭 sessionId={} userId={} storeId={}",
                        pushSession.getId(), pushSession.getUserId(), pushSession.getStoreId());
                sessions.close(pushSession, DUPLICATE_AUTH);
            }
            case HEARTBEAT -> sessions.send(pushSession,
                    MessageDTO.heartbeat(pushSession.getStoreId(), pushSession.getId()));
            default -> log.warn("客户端不应发送 {}，忽略 sessionId={} userId={}",
                    type, pushSession.getId(), pushSession.getUserId());
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessions.remove(session.getId());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.warn("WS 传输异常 sessionId={} err={}", session.getId(), exception.toString());
        PushSession pushSession = sessions.find(session.getId());
        if (pushSession != null) {
            sessions.close(pushSession, TRANSPORT_ERROR);
        } else {
            closeQuietly(session, TRANSPORT_ERROR);
        }
    }

    private void handleAuth(PushSession pushSession, MessageDTO inbound) {
        String token = inbound.getToken();
        if (token == null || token.isBlank()) {
            reject(pushSession, null, null, "缺少令牌");
            return;
        }
        Long claimedStoreId = inbound.getStoreId();
        if (claimedStoreId == null) {
            reject(pushSession, null, null, "缺少 storeId");
            return;
        }
        try {
            Claims claims = jwtUtil.parse(token.trim());
            if (jwtUtil.isGuest(claims)) {
                reject(pushSession, null, claimedStoreId, "访客令牌不可用于推送通道");
                return;
            }
            Long userId = jwtUtil.userIdOf(claims);
            LoginUser user = userService.loadByUserId(userId);
            Long accountStoreId = user.getStoreId();
            if (accountStoreId == null || accountStoreId == 0L) {
                reject(pushSession, userId, claimedStoreId, "总部账号本轮不支持推送订阅");
                return;
            }
            if (!accountStoreId.equals(claimedStoreId)) {
                reject(pushSession, userId, claimedStoreId, "门店与账号不一致");
                return;
            }
            sessions.authenticate(pushSession, userId, accountStoreId);
            sessions.send(pushSession, MessageDTO.authAccepted(accountStoreId, userId));
            log.info("WS AUTH 成功 sessionId={} userId={} storeId={}", pushSession.getId(), userId, accountStoreId);
        } catch (BizException e) {
            reject(pushSession, null, claimedStoreId, e.getMessage());
        } catch (Exception e) {
            log.warn("WS AUTH 异常 sessionId={} err={}", pushSession.getId(), e.toString());
            reject(pushSession, null, claimedStoreId, "鉴权失败");
        }
    }

    /** 失败回执 + 立即关闭。日志只打结果与原因，不打令牌。 */
    private void reject(PushSession pushSession, Long userId, Long claimedStoreId, String reason) {
        log.warn("WS AUTH 失败 sessionId={} userId={} 声明storeId={} reason={}",
                pushSession.getId(), userId, claimedStoreId, reason);
        sessions.send(pushSession, MessageDTO.authRejected(reason));
        sessions.close(pushSession, AUTH_FAILED);
    }

    private void onAuthTimeout(PushSession pushSession) {
        if (pushSession.isAuthenticated() || sessions.find(pushSession.getId()) == null) {
            return;
        }
        log.warn("WS 未在 {} 秒内完成 AUTH，服务端主动关闭 sessionId={}",
                properties.getAuthTimeoutSeconds(), pushSession.getId());
        sessions.close(pushSession, AUTH_TIMEOUT);
    }

    private void closeQuietly(WebSocketSession session, CloseStatus status) {
        try {
            if (session.isOpen()) {
                session.close(status);
            }
        } catch (Exception e) {
            log.warn("关闭 WS 连接失败 sessionId={} err={}", session.getId(), e.toString());
        }
    }
}
