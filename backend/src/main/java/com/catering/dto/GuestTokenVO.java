package com.catering.dto;

/**
 * 访客令牌响应。只含令牌与桌台/门店的展示信息，不含任何菜品或账号数据。
 * <p>
 * {@code expiresAt} 为服务端毫秒时间戳；前端据此在到期前主动重换，而不是等 401 才发现过期。
 */
public record GuestTokenVO(
        String token,
        long expiresAt,
        Long storeId,
        String storeName,
        Long tableId,
        String tableNo,
        Integer tableStatus
) {
}