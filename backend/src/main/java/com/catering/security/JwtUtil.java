package com.catering.security;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;

/**
 * 令牌签发与校验。载荷只放稳定标识（工号、角色、门店），权限实时以数据库为准；
 * 门店标识只从令牌解析，任何接口都不接受前端传 storeId 作为权限依据。
 * <p>
 * 两类令牌共用一把密钥，靠 {@code scope} 声明区分：员工令牌不带 scope，访客令牌带 {@code scope=guest}。
 * 校验端必须按 scope 显式判断，不得只看路径前缀——否则员工令牌能进顾客端，访客令牌也能进后台。
 */
@Slf4j
@Component
public class JwtUtil {

    private static final String CLAIM_USERNAME = "username";
    private static final String CLAIM_ROLE = "role";
    private static final String CLAIM_STORE_ID = "storeId";
    private static final String CLAIM_TABLE_ID = "tableId";
    private static final String CLAIM_SCOPE = "scope";

    /** 访客令牌的 scope 取值。员工令牌不带 scope 声明，两者靠此声明区分而不是靠路径前缀。 */
    public static final String SCOPE_GUEST = "guest";

    private final SecretKey key;
    private final long expireSeconds;
    private final long guestExpireSeconds;

    public JwtUtil(@Value("${jwt.secret}") String secret,
                   @Value("${jwt.expire-seconds}") long expireSeconds,
                   @Value("${guest-token.expire-seconds}") long guestExpireSeconds) {
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.expireSeconds = expireSeconds;
        this.guestExpireSeconds = guestExpireSeconds;
    }

    public String generate(LoginUser user) {
        Date now = new Date();
        Date expiry = new Date(now.getTime() + expireSeconds * 1000L);
        return Jwts.builder()
                .setSubject(String.valueOf(user.getUserId()))
                .claim(CLAIM_USERNAME, user.getUsername())
                .claim(CLAIM_ROLE, user.getRoleCode())
                .claim(CLAIM_STORE_ID, user.getStoreId())
                .setIssuedAt(now)
                .setExpiration(expiry)
                .signWith(key)
                .compact();
    }

    /**
     * 签发访客令牌：30 分钟、scope=guest、只绑定 storeId 与 tableId。
     * 载荷里没有工号、角色与权限——顾客没有账号，门店与桌台就是它的全部身份。
     */
    public String generateGuest(Long storeId, Long tableId) {
        Date now = new Date();
        Date expiry = new Date(now.getTime() + guestExpireSeconds * 1000L);
        return Jwts.builder()
                .setSubject(SCOPE_GUEST)
                .claim(CLAIM_SCOPE, SCOPE_GUEST)
                .claim(CLAIM_STORE_ID, storeId)
                .claim(CLAIM_TABLE_ID, tableId)
                .setIssuedAt(now)
                .setExpiration(expiry)
                .signWith(key)
                .compact();
    }

    /**
     * 解析令牌。任何非法或过期令牌统一抛 401，由拦截器转为 HTTP 401 + code 401。
     */
    public Claims parse(String token) {
        try {
            return Jwts.parserBuilder()
                    .setSigningKey(key)
                    .build()
                    .parseClaimsJws(token)
                    .getBody();
        } catch (ExpiredJwtException e) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "登录已过期，请重新登录");
        } catch (JwtException | IllegalArgumentException e) {
            log.warn("非法令牌：{}", e.getMessage());
            throw new BizException(ErrorCode.UNAUTHORIZED, "令牌无效");
        }
    }

    /** 令牌是否访客令牌。员工令牌不带 scope，因此只有显式 guest 才算访客。 */
    public boolean isGuest(Claims claims) {
        return SCOPE_GUEST.equals(claims.get(CLAIM_SCOPE, String.class));
    }

    public Long storeIdOf(Claims claims) {
        Number value = claims.get(CLAIM_STORE_ID, Number.class);
        return value == null ? null : value.longValue();
    }

    public Long tableIdOf(Claims claims) {
        Number value = claims.get(CLAIM_TABLE_ID, Number.class);
        return value == null ? null : value.longValue();
    }

    public long getExpireSeconds() {
        return expireSeconds;
    }

    public long getGuestExpireSeconds() {
        return guestExpireSeconds;
    }

    /** 本次签发令牌的到期时间（毫秒时间戳），随登录响应与 /me 返回给前端。 */
    public long expiresAtMillis() {
        return System.currentTimeMillis() + expireSeconds * 1000L;
    }

    /** 从令牌声明中读取到期时间（毫秒），供 /me 在请求时返回当前令牌的真实到期点。 */
    public long expiresAtMillis(Claims claims) {
        return claims.getExpiration().getTime();
    }

    /** 令牌被篡改或过期时，业务接口只依赖工号重新查库，角色与门店以库为准。 */
    public Long userIdOf(Claims claims) {
        return Long.valueOf(claims.getSubject());
    }
}