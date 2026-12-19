package com.catering.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;

/**
 * 模拟支付回调签名：sign = Base64Url( HMAC-SHA256( "payNo|timestamp", payment.callback-secret ) )。
 * <p>
 * 密钥优先取 {@code PAY_CALLBACK_SECRET}，未单独配置时回退 {@code QR_SIGN_SECRET}；
 * 时间戳窗口由 {@code payment.callback-max-skew-seconds}（默认 300 秒）限制，防止旧请求重放。
 * 只做签名校验，不包含任何真实支付通道的证书/验签。
 */
@Component
public class PaymentCallbackSigner {

    private static final String ALGORITHM = "HmacSHA256";
    private static final int MIN_SECRET_BYTES = 32;

    private final byte[] secret;
    private final long maxSkewMillis;

    public PaymentCallbackSigner(@Value("${payment.callback-secret}") String secret,
                                 @Value("${payment.callback-max-skew-seconds:300}") long maxSkewSeconds) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(
                    "未配置 PAY_CALLBACK_SECRET（或回退的 QR_SIGN_SECRET）：支付回调签名密钥不允许为空");
        }
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("支付回调签名密钥过短（" + bytes.length + " 字节），需至少 "
                    + MIN_SECRET_BYTES + " 字节，可用 openssl rand -base64 32 生成");
        }
        this.secret = bytes;
        this.maxSkewMillis = Math.max(1L, maxSkewSeconds) * 1000L;
    }

    /** 签名原文 payNo|timestamp（毫秒）。 */
    public String sign(String payNo, long timestamp) {
        String payload = payNo + "|" + timestamp;
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret, ALGORITHM));
            byte[] digest = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("支付回调签名计算失败", e);
        }
    }

    /** 常量时间比较，避免按字符提前返回造成时序侧信道。 */
    public boolean verify(String payNo, long timestamp, String sign) {
        if (sign == null || sign.isBlank()) {
            return false;
        }
        byte[] expected = sign(payNo, timestamp).getBytes(StandardCharsets.UTF_8);
        byte[] actual = sign.trim().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, actual);
    }

    /** 时间戳是否在允许窗口内（绝对差不超过 maxSkewMillis）。 */
    public boolean timestampFresh(long timestamp) {
        return Math.abs(System.currentTimeMillis() - timestamp) <= maxSkewMillis;
    }
}
