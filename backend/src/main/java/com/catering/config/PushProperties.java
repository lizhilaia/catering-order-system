package com.catering.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 推送通道参数。默认值即任务书口径（5s AUTH 超时 / 30s 心跳 / 连续两次无响应 = 60s 判死），
 * 契约测试里有一条用例专门锁住这组默认值，防止有人把生产默认改小。
 *
 * <p>测试需要跑得快时用 {@code @SpringBootTest(properties = ...)} 覆盖，不改这里的默认值。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "push")
public class PushProperties {

    /** 连接建立后必须在这个时间内完成 AUTH，否则服务端主动关闭（任务书 6.4）。 */
    private int authTimeoutSeconds = 5;

    /** 客户端心跳间隔。服务端只按它推算「连续两次无响应」的阈值，不强制校验客户端是否守时。 */
    private int heartbeatSeconds = 30;

    /** 空闲多久判定断线。默认 60s = 连续两次心跳无响应。 */
    private int idleTimeoutSeconds = 60;

    /** 心跳清理扫描周期。服务端最长断开延迟 = idleTimeoutSeconds + 本周期。 */
    private long sweepIntervalMs = 10_000L;

    /** 每个门店分组的投递队列上限。满了丢弃并记 warn，不阻塞业务线程（推送失败不重复补发）。 */
    private int queueCapacity = 1000;

    /** 单条文本消息上限（字节）。超过即关闭连接并记 warn。 */
    private int maxTextBytes = 64 * 1024;
}
