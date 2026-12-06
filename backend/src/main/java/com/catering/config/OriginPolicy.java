package com.catering.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 浏览器来源白名单的<b>唯一来源</b>：HTTP CORS（{@link WebConfig}）与 WebSocket 握手
 * （{@link WebSocketConfig}）同读这一份配置 {@code cors.allowed-origin-patterns}，避免两处各写一遍必然漂移。
 *
 * <p>默认只放行本机开发端口。演示环境后厨端与收银端在同一局域网（任务书 2.3）时，
 * 用环境变量覆盖即可，<b>不需要改源码</b>：
 * <pre>
 * CORS_ALLOWED_ORIGIN_PATTERNS=http://localhost:*,http://192.168.1.10:*
 * </pre>
 * 生产不要放开成 {@code *}：带 {@code allowCredentials(true)} 的通配来源等于对任意站点开门。
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "cors")
public class OriginPolicy {

    /** 默认与 I-03 起的 CORS 口径一致；application.yml 里也显式写了一份，便于按环境修改。 */
    private List<String> allowedOriginPatterns = new ArrayList<>(List.of(
            "http://localhost:*",
            "http://127.0.0.1:*"
    ));

    /**
     * {@code WebSocketHandlerRegistry.setAllowedOriginPatterns} 与 {@code CorsRegistry} 都接受可变参数，
     * 这里统一出口，避免调用方各自 toArray。
     */
    public String[] patterns() {
        return allowedOriginPatterns.toArray(String[]::new);
    }
}