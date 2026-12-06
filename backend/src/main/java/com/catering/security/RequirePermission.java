package com.catering.security;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 服务端权限点判定。取值必须是 {@link PermissionCode} 中的权限码，如 admin:*、store:manage。
 * <p>
 * 放行规则只有一条：当前角色等级 ≥ 该权限点的最小角色。总部（admin:* 通配）视为拥有全部权限点。
 * 不再提供 hqOnly 之类的布尔旁路——能用权限点表达的判断一律用权限点，否则以后只会改漏一处。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RequirePermission {

    String value();
}