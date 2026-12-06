package com.catering.push;

import lombok.Getter;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

import java.util.concurrent.ScheduledFuture;

/**
 * 一条推送会话的服务端状态。
 *
 * <p>{@code storeId} 只在 AUTH 通过后由<b>账号记录</b>写入，是分组的唯一 key；
 * 消息体里的 storeId 永远不能覆盖它（防换店与会话劫持）。
 */
@Getter
public class PushSession {

    private final WebSocketSession session;
    private final String id;
    private volatile Long userId;
    private volatile Long storeId;
    private volatile boolean authenticated;
    private volatile long lastSeen;
    private volatile ScheduledFuture<?> authTimeout;

    public PushSession(WebSocketSession session) {
        this.session = session;
        this.id = session.getId();
        this.lastSeen = System.currentTimeMillis();
    }

    public void markAuthenticated(Long userId, Long storeId) {
        this.userId = userId;
        this.storeId = storeId;
        this.authenticated = true;
        this.lastSeen = System.currentTimeMillis();
    }

    public void touch() {
        this.lastSeen = System.currentTimeMillis();
    }

    public void setAuthTimeout(ScheduledFuture<?> authTimeout) {
        this.authTimeout = authTimeout;
    }

    /** AUTH 通过或连接断开时都要取消，避免超时任务在会话消失后仍然触发。 */
    public void cancelAuthTimeout() {
        ScheduledFuture<?> future = this.authTimeout;
        if (future != null) {
            future.cancel(false);
            this.authTimeout = null;
        }
    }

    public boolean isOpen() {
        return session.isOpen();
    }

    public void close(CloseStatus status) {
        try {
            if (session.isOpen()) {
                session.close(status);
            }
        } catch (Exception ignored) {
            // 关闭失败无所谓：afterConnectionClosed 仍会走清理
        }
    }
}
