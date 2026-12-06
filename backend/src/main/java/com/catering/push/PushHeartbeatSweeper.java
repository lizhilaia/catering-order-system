package com.catering.push;

import com.catering.config.PushProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 心跳清理：按 {@code push.sweep-interval-ms}（默认 10s）扫描一次，
 * 把空闲超过 {@code push.idle-timeout-seconds}（默认 60s = 连续两次心跳无响应）的会话关闭并清理。
 *
 * <p>因此服务端最长断开延迟 = idleTimeout + 扫描周期（默认 70s），README 7.15 与交接卡都写明这一点，
 * 免得 I-09 的客户端假设「服务端 60s 整点断开」。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PushHeartbeatSweeper {

    private final SessionManager sessions;
    private final PushProperties properties;

    @Scheduled(fixedDelayString = "${push.sweep-interval-ms:10000}")
    public void sweep() {
        try {
            int closed = sessions.sweepIdle(idleTimeoutMillis());
            if (closed > 0) {
                log.info("心跳清理完成，关闭 {} 条空闲会话", closed);
            }
        } catch (Exception e) {
            // 清理任务自身绝不能把调度线程带崩
            log.warn("心跳清理异常 err={}", e.toString());
        }
    }

    /**
     * 判死阈值：配置的 idleTimeout 与「连续两次心跳」取大者——
     * 防止有人把 idleTimeout 配得比两次心跳还短，导致正常客户端被误杀。
     */
    private long idleTimeoutMillis() {
        long configured = properties.getIdleTimeoutSeconds() * 1000L;
        long twoHeartbeats = properties.getHeartbeatSeconds() * 2L * 1000L;
        return Math.max(configured, twoHeartbeats);
    }
}
