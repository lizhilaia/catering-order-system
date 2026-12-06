package com.catering.security;

import lombok.Data;

import java.util.List;

/**
 * 已认证用户上下文快照。只由服务端从令牌与数据库组装，不接收前端传入。
 * <p>
 * 角色编码只允许 {@link #ROLE_HQ_ADMIN}、{@link #ROLE_MANAGER}、{@link #ROLE_CASHIER} 三种，
 * 与 sys_role.role_code 一致；判权走权限点的最小角色等级，不在这里做字符串比较。
 */
@Data
public class LoginUser {

    /** 总部管理员角色编码。全链路统一为 HQ_ADMIN，旧值 "HQ" 已废弃。 */
    public static final String ROLE_HQ_ADMIN = "HQ_ADMIN";
    public static final String ROLE_MANAGER = "MANAGER";
    public static final String ROLE_CASHIER = "CASHIER";

    private Long userId;
    private String username;
    private String realName;
    private String roleCode;
    private Long storeId;
    private String storeName;
    private List<String> permissions;
    /** 当前令牌到期时间（毫秒）。登录时由签发结果填充，请求时由拦截器从令牌声明填充。 */
    private Long expiresAt;

    /** 是否总部管理员。只比较角色编码常量，不出现裸字符串。 */
    public boolean isHq() {
        return ROLE_HQ_ADMIN.equals(roleCode);
    }
}