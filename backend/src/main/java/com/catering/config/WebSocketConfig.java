package com.catering.config;

import com.catering.push.PushWebSocketHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

/**
 * 推送通道的 WebSocket 配置。
 *
 * <h3>端点</h3>
 * {@code GET /ws/push}。握手<b>不</b>经过 {@code AuthenticationFilter}（它只注册在 {@code /api/*}），
 * 所以本类不碰 {@code PUBLIC_ENDPOINTS}，也不把它登记成免鉴权公开端点——
 * 鉴权在 AUTH 消息里做，见 {@link PushWebSocketHandler}。
 *
 * <h3>来源白名单</h3>
 * 与 HTTP CORS 共用 {@link OriginPolicy}（配置项 {@code cors.allowed-origin-patterns}），两处不各写一份。
 */
@Configuration
@EnableWebSocket
@RequiredArgsConstructor
@EnableConfigurationProperties(PushProperties.class)
public class WebSocketConfig implements WebSocketConfigurer {

    private final PushWebSocketHandler pushWebSocketHandler;
    private final PushProperties properties;
    private final OriginPolicy originPolicy;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(pushWebSocketHandler, "/ws/push")
                .setAllowedOriginPatterns(originPolicy.patterns());
    }

    /**
     * 容器级缓冲上限给到处理器的两倍：64KB–128KB 由处理器自己关连接并记 warn（口径可控），
     * 超过 128KB 才由容器直接拒。会话空闲超时交给自己的心跳清理，不用容器的默认空闲判定。
     *
     * <p>{@code push.container-limits} 默认开启；MockMvc（MOCK）环境里 ServletContext 没有
     * {@code ServerContainer}，此时置 false 跳过（测试 profile 已关，两个 RANDOM_PORT 测试类显式打开）。
     */
    @Bean
    @ConditionalOnProperty(prefix = "push", name = "container-limits", havingValue = "true", matchIfMissing = true)
    public ServletServerContainerFactoryBean pushWebSocketContainer() {
        ServletServerContainerFactoryBean container = new ServletServerContainerFactoryBean();
        container.setMaxTextMessageBufferSize(properties.getMaxTextBytes() * 2);
        container.setMaxBinaryMessageBufferSize(properties.getMaxTextBytes() * 2);
        container.setMaxSessionIdleTimeout(0L);
        return container;
    }
}
