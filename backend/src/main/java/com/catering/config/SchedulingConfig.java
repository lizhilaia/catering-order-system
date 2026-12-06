package com.catering.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 定时任务线程池。{@code @EnableScheduling} 在 {@code CateringApplication} 上开启，
 * 本类只提供那个被 {@code @Scheduled} 与 AUTH 超时任务共用的调度器。
 *
 * <p>单独放一个配置类：{@code PushWebSocketHandler} 构造注入 {@link TaskScheduler}，
 * 若把 bean 定义在 {@code WebSocketConfig} 里，配置类 → handler → 调度器 → 配置类会成环。
 */
@Configuration
public class SchedulingConfig {

    /** 名为 taskScheduler，Spring 的 @Scheduled 默认按这个名字找；2 线程，心跳扫描与 AUTH 超时互不饿死。 */
    @Bean
    public TaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("push-sched-");
        scheduler.setDaemon(true);
        scheduler.initialize();
        return scheduler;
    }
}
