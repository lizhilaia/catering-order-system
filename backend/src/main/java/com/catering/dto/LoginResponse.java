package com.catering.dto;

/**
 * 登录响应。expiresAt 为令牌到期的服务端毫秒时间戳，前端据此在到期前提示或静默刷新。
 */
public record LoginResponse(String token, long expiresIn, long expiresAt, AuthUserVO user) {
}