package com.catering.security;

/**
 * 当前请求的登录用户。由 AuthenticationFilter 在请求进入时写入、结束时清理。
 * 业务代码一律通过此工具取当前用户与门店，不信任任何前端传入的 storeId。
 */
public final class UserContext {

    private static final ThreadLocal<LoginUser> HOLDER = new ThreadLocal<>();

    private UserContext() {
    }

    public static void set(LoginUser user) {
        HOLDER.set(user);
    }

    public static LoginUser get() {
        return HOLDER.get();
    }

    public static LoginUser require() {
        LoginUser user = HOLDER.get();
        if (user == null) {
            throw new com.catering.common.BizException(com.catering.common.ErrorCode.UNAUTHORIZED);
        }
        return user;
    }

    public static Long currentStoreId() {
        return require().getStoreId();
    }

    public static void clear() {
        HOLDER.remove();
    }
}