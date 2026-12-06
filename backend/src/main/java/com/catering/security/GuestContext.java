package com.catering.security;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;

/**
 * 当前请求的访客上下文。只由 {@link AuthenticationFilter} 在访客令牌校验通过后写入，
 * 由 {@link GuestScopeInterceptor#afterCompletion} 清理。
 * <p>
 * 与 {@link UserContext} 分开存放：顾客没有账号、角色与权限，硬塞进 LoginUser 会让「判权」与
 * 「无账号访问」两套语义混在一起，后续容易误判。顾客端门店一律取 {@link #storeId()}，不接受前端传参。
 * <p>
 * 清理点固定在拦截器的 afterCompletion（无论控制器抛不抛异常都会执行），不依赖 Controller 的 finally——
 * 业务代码忘记写 finally 时，ThreadLocal 会把这些值带到下一个复用到该线程的请求上。
 */
public final class GuestContext {

    private static final ThreadLocal<Guest> HOLDER = new ThreadLocal<>();

    private GuestContext() {
    }

    public static void set(Guest guest) {
        HOLDER.set(guest);
    }

    public static Guest get() {
        return HOLDER.get();
    }

    public static Guest require() {
        Guest guest = HOLDER.get();
        if (guest == null) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅限顾客端访客令牌访问");
        }
        return guest;
    }

    public static Long storeId() {
        return require().storeId();
    }

    public static Long tableId() {
        return require().tableId();
    }

    public static void clear() {
        HOLDER.remove();
    }

    /** 访客身份：门店、桌台、到期时间。没有工号与角色，也不该有。 */
    public record Guest(Long storeId, Long tableId, Long expiresAt) {
    }
}