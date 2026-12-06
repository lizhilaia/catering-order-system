package com.catering.security;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Arrays;

/**
 * 越权拦截器，两层校验：
 * 1. 方法上的 {@link RequirePermission} 权限点，按角色权限串在服务端判定；
 * 2. 请求参数或请求头携带的 storeId，门店账号与之不一致即 403，且不进入业务方法、不返回任何数据。
 * 门店标识的权威来源始终是令牌对应的账号记录；本类只用于拒绝显式越权请求。
 * <p>
 * 认证本身由 {@link AuthenticationFilter} 在前置过滤器完成；本拦截器假定 {@link UserContext} 已就绪，
 * 仅在上下文缺失时兜底拒绝。
 */
public class StoreScopeInterceptor implements HandlerInterceptor {

    public static final String STORE_ID_PARAM = "storeId";
    public static final String STORE_ID_HEADER = "X-Store-Id";

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        LoginUser user = UserContext.get();
        if (user == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }

        if (handler instanceof HandlerMethod handlerMethod) {
            RequirePermission required = handlerMethod.getMethodAnnotation(RequirePermission.class);
            if (required != null && !isGranted(user, required.value())) {
                throw new BizException(ErrorCode.FORBIDDEN, "无权限执行该操作");
            }
            // KDS、POS 桌台（table:open）与 POS 开单/结算（order:create / order:settle）的门店口径都是
            // 「只认令牌，带 storeId 参数即 4001」，由 controller 自己判。这里不能先按「越店 403」处理，否则同一请求传本店是 4001、
            // 传别店变 403，契约就不统一了。
            if (skipsStoreParamCheck(required)) {
                return true;
            }
        }

        if (!user.isHq()) {
            Long requested = readStoreId(request);
            if (requested != null && !requested.equals(user.getStoreId())) {
                throw new BizException(ErrorCode.FORBIDDEN, "无权访问其他门店的数据");
            }
        }
        return true;
    }

    /** KDS 端（kds:*）与 POS 端（table:open、order:create、order:settle、refund:apply、refund:audit）的门店参数校验下沉到 controller，统一返回 4001。 */
    private boolean skipsStoreParamCheck(RequirePermission required) {
        if (required == null) {
            return false;
        }
        return required.value().startsWith("kds:")
                || PermissionCode.TABLE_OPEN.getCode().equals(required.value())
                || PermissionCode.ORDER_CREATE.getCode().equals(required.value())
                || PermissionCode.ORDER_SETTLE.getCode().equals(required.value())
                || PermissionCode.REFUND_APPLY.getCode().equals(required.value())
                || PermissionCode.REFUND_AUDIT.getCode().equals(required.value());
    }

    /** 业务层校验目标门店归属，供路径变量或请求体携带门店的场景调用。 */
    public static void assertStoreAccess(Long storeId) {
        LoginUser user = UserContext.require();
        if (user.isHq()) {
            return;
        }
        if (storeId == null || !storeId.equals(user.getStoreId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权访问其他门店的数据");
        }
    }

    /**
     * 权限判定只有一条规则：当前角色等级 ≥ 该权限点的最小角色。
     * 总部（admin:*）通配全部权限点，等价于最高等级，天然通过。
     */
    private boolean isGranted(LoginUser user, String permission) {
        if (hasWildcard(user, permission)) {
            return true;
        }
        PermissionCode.Role required = minRoleOf(permission);
        return required != null
                && PermissionCode.roleOf(user.getRoleCode()).level() >= required.level();
    }

    /** 权限串里显式包含该码，或持有 admin:* 通配。 */
    private boolean hasWildcard(LoginUser user, String permission) {
        if (user.getPermissions() == null) {
            return false;
        }
        return user.getPermissions().stream().anyMatch(granted ->
                granted.equals(permission)
                        || (granted.endsWith(":*") && permission.startsWith(granted.substring(0, granted.length() - 1))));
    }

    /** 按权限码查清单里的最小角色；清单外的码一律不授予。 */
    private PermissionCode.Role minRoleOf(String permission) {
        for (PermissionCode code : PermissionCode.values()) {
            if (code.getCode().equals(permission)) {
                return code.getMinRole();
            }
        }
        return null;
    }

    private Long readStoreId(HttpServletRequest request) {
        String raw = request.getParameter(STORE_ID_PARAM);
        if (raw == null) {
            raw = request.getHeader(STORE_ID_HEADER);
        }
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}