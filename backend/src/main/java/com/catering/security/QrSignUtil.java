package com.catering.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;

/**
 * 桌台二维码签名：sig = Base64Url( HMAC-SHA256( "storeId|tableId", qr.sign-secret ) )。
 * <p>
 * I-03 生成二维码时写入 sig；I-05 的 POST /api/customer/guest-token 校验 sig 后才签发访客令牌。
 * 签名只绑定门店与桌台，不含手机号、密钥或时间戳。
 * <p>
 * 密钥没有默认值：{@code QR_SIGN_SECRET} 未配置或过短时启动直接失败，避免开发密钥被带进生产。
 */
@Component
public class QrSignUtil {

    private static final String ALGORITHM = "HmacSHA256";
    /** HMAC-SHA256 密钥至少 32 字节。 */
    private static final int MIN_SECRET_BYTES = 32;

    private final byte[] secret;

    public QrSignUtil(@Value("${qr.sign-secret}") String secret) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(
                    "未配置 QR_SIGN_SECRET：二维码签名密钥不允许有默认值，请用环境变量注入（openssl rand -base64 32）");
        }
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(
                    "QR_SIGN_SECRET 过短（" + bytes.length + " 字节），需至少 " + MIN_SECRET_BYTES
                            + " 字节，可用 openssl rand -base64 32 生成");
        }
        this.secret = bytes;
    }

    public String sign(Long storeId, Long tableId) {
        String payload = storeId + "|" + tableId;
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret, ALGORITHM));
            byte[] digest = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("二维码签名计算失败", e);
        }
    }

    /** 常量时间比较，避免按字符提前返回造成时序侧信道。 */
    public boolean verify(Long storeId, Long tableId, String sig) {
        if (sig == null || sig.isBlank()) {
            return false;
        }
        byte[] expected = sign(storeId, tableId).getBytes(StandardCharsets.UTF_8);
        byte[] actual = sig.getBytes(StandardCharsets.UTF_8);
        return java.security.MessageDigest.isEqual(expected, actual);
    }

    /** 二维码内容：pages/menu?storeId=XX&tableId=XX&sig=XX，与任务书 4.3 与 I-05 的解析约定一致。 */
    public String qrContent(Long storeId, Long tableId) {
        return "pages/menu?storeId=" + storeId + "&tableId=" + tableId + "&sig=" + sign(storeId, tableId);
    }
}