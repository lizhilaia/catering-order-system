package com.catering.dto;

import java.util.List;

/**
 * 登录用户信息。绝不包含 password 字段。
 * expiresAt 为当前令牌到期的服务端毫秒时间戳，随 /me 每次返回，供前端提示续期。
 */
public record AuthUserVO(
        Long id,
        String username,
        String realName,
        String roleCode,
        String roleName,
        Long storeId,
        String storeName,
        List<String> permissions,
        Long expiresAt
) {
}