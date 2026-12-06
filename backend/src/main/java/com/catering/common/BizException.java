package com.catering.common;

import lombok.Getter;

/**
 * 业务异常，携带明确状态码与可读提示，由全局异常处理器转换为统一响应。
 * HTTP 状态由 {@link ErrorCode#httpStatusOf(int)} 推导，保证 body 的 code 与 HTTP 状态一致。
 */
@Getter
public class BizException extends RuntimeException {

    private final int code;

    public BizException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.code = errorCode.getCode();
    }

    public BizException(ErrorCode errorCode, String message) {
        super(message);
        this.code = errorCode.getCode();
    }
}