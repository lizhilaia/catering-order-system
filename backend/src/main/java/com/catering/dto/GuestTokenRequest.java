package com.catering.dto;

/**
 * 扫码换访客令牌的请求体。三个字段都来自二维码 {@code pages/menu?storeId=&tableId=&sig=}。
 * <p>
 * 这里允许出现 storeId，是因为它是「待验证的扫码参数」而非「权限依据」：服务端会把它与表 id
 * 一起重新算签名，签名对不上就拒绝，所以它本身不构成越权入口。换到令牌之后，
 * {@code /api/customer/**} 一律不接受 storeId 参数，门店只从令牌取。
 */
public record GuestTokenRequest(Long storeId, Long tableId, String sig) {
}