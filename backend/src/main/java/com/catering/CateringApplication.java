package com.catering;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 定时任务在本类统一开启（I-08 心跳清理是第一个使用者）：
 * {@code @Scheduled} 的扫描周期与 AUTH 超时任务共用 {@code WebSocketConfig.taskScheduler}。
 */
@SpringBootApplication
@MapperScan("com.catering.mapper")
@EnableScheduling
public class CateringApplication {

    public static void main(String[] args) {
        SpringApplication.run(CateringApplication.class, args);
    }
}