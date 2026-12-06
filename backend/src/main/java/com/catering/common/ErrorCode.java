package com.catering.common;

import lombok.Getter;

/**
 * 业务状态码，与 HTTP 状态双写一致（任务书 6.1 条）：
 * 传输层错误 401/403/404 的 code 与 HTTP 状态同值；
 * 业务拒绝 4001-4005 挂在 HTTP 400 上，body 保留具体业务码；
 * 5000 为服务异常专用，挂在 HTTP 500 上。
 */
@Getter
public enum ErrorCode {

    SUCCESS(0, 200, "操作成功"),

    UNAUTHORIZED(401, 401, "未登录或登录已过期"),
    FORBIDDEN(403, 403, "无权限执行该操作"),
    NOT_FOUND(404, 404, "请求的资源不存在"),

    PARAM_ERROR(4001, 400, "参数校验失败"),
    TABLE_UNAVAILABLE(4002, 400, "桌台不可用"),
    STOCK_NOT_ENOUGH(4003, 400, "库存不足"),
    ORDER_STATUS_NOT_ALLOWED(4004, 400, "当前订单状态不允许该操作"),
    LOGIN_FAILED(4005, 400, "账号或密码错误"),

    ERROR(5000, 500, "服务异常，请稍后重试");

    private final int code;
    private final int httpStatus;
    private final String message;

    ErrorCode(int code, int httpStatus, String message) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.message = message;
    }

    /**
     * 按业务码反查 HTTP 状态，供拦截器等无法拿到枚举的场景使用。
     */
    public static int httpStatusOf(int code) {
        for (ErrorCode value : values()) {
            if (value.code == code) {
                return value.httpStatus;
            }
        }
        // 4001-4005 之外的自定义业务码，统一按业务拒绝处理
        return code >= 4000 && code < 5000 ? 400 : 500;
    }
}