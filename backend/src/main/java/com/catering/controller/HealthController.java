package com.catering.controller;

import com.catering.common.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 依赖探针。属公开端点，返回体固定为 {@code {"code":0,"message":"操作成功","data":{"status":"up"}}}。
 * <p>
 * 公开端点只允许返回「不含任何业务数据、不做写操作」的最小信息，故不暴露服务名、版本、主机名、
 * 依赖清单或数据库连接状态。需要库连通性探测时另建需登录的 {@code GET /api/admin/health/db}，不并入本端点。
 */
@RestController
@RequestMapping("/api")
public class HealthController {

    @GetMapping("/health")
    public Result<Map<String, Object>> health() {
        return Result.success(Map.of("status", "up"));
    }
}