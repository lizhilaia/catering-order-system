package com.catering.security;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 顾客端越权拦截器，只挂在 {@code /api/customer/**}（公开的 guest-token 已在 WebConfig 排除）。
 * <p>
 * 两条规则：
 * <ol>
 *   <li>要求 {@link GuestContext} 已就绪。它是 {@link AuthenticationFilter} 在 scope=guest 校验通过后写入的，
 *       这里缺失即视为未经访客认证，兜底拒绝。</li>
 *   <li>不接受任何由前端指定的门店：请求参数 {@code storeId} 或请求头 {@code X-Store-Id} 出现即 4001，
 *       而不是静默忽略——静默忽略会让前端以为传参生效，门店范围永远以令牌为准（任务书 4.3）。</li>
 * </ol>
 * 上下文清理由 {@link #afterCompletion} 负责，无论控制器是否抛异常都会执行。
 */
public class GuestScopeInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (GuestContext.get() == null) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅限顾客端访客令牌访问");
        }
        if (carriesStoreId(request)) {
            throw new BizException(ErrorCode.PARAM_ERROR,
                    "顾客端接口不接受 storeId，门店由扫码令牌确定");
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        GuestContext.clear();
    }

    private boolean carriesStoreId(HttpServletRequest request) {
        String param = request.getParameter(StoreScopeInterceptor.STORE_ID_PARAM);
        if (param != null) {
            return true;
        }
        String header = request.getHeader(StoreScopeInterceptor.STORE_ID_HEADER);
        return header != null && !header.isBlank();
    }
}