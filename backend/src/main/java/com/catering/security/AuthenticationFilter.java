package com.catering.security;

import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.Result;
import com.catering.service.UserService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 认证闸门：默认拒绝 + 白名单，校验通过后按令牌 scope 写入员工上下文或访客上下文。
 * <p>
 * 之所以是 Servlet 过滤器而不是 {@code HandlerInterceptor}：拦截器只在请求已匹配到控制器之后才执行，
 * 未登记的路径会直接由 MVC 抛 404 而完全跳过拦截器——那正是「漏登记即默认放行」的漏洞。
 * 过滤器运行在 MVC 之前，因此未登记路径在无令牌时返回 401，而不是先被放行再落成 404。
 * <p>
 * scope 规则（I-05）：员工令牌只对 {@code /api/customer/**} 以外有效，访客令牌只对
 * {@code /api/customer/**} 有效，交叉访问一律 403。判定依据是令牌声明而不是路径前缀，
 * 所以把某个路径挪个位置不会顺带改变谁能进来。
 * <p>
 * 闸门只覆盖 {@code /api/**}：非 /api 路径（接口文档、静态资源、错误页）不受本闸门约束，
 * 其 404 语义保持不变。白名单逐条登记并注明原因，未登记的 /api 路径一律 401。
 */
public class AuthenticationFilter extends OncePerRequestFilter {

    private static final String AUTH_HEADER = "Authorization";
    private static final String BEARER = "Bearer ";
    private static final String API_PREFIX = "/api/";
    /** 顾客端前缀。访客令牌只在这段路径内有效，员工令牌不得进入。 */
    private static final String CUSTOMER_PREFIX = "/api/customer/";

    /**
     * 公开端点清单（唯一来源）。逐条登记原因，未登记即拒绝。
     * 前三条受 /api 闸门约束；后三条不在 /api 之下、不经过本过滤器，登记在此只为让公开面只有一个清单。
     * 新增公开端点必须同时改本清单与 README 7.1，并在交接卡写明理由。
     */
    public static final List<PublicEndpoint> PUBLIC_ENDPOINTS = List.of(
            new PublicEndpoint("POST", "/api/auth/login", "登录：唯一的口令换令牌入口"),
            new PublicEndpoint("POST", "/api/customer/guest-token", "扫码换访客令牌（I-05）：以二维码签名 sig 换取 30 分钟 "
                    + "scope=guest 令牌；返回体只含令牌与桌台/门店展示信息，不做写操作"),
            new PublicEndpoint("GET", "/api/health", "依赖探针：返回体不含任何业务数据，不做写操作"),
            new PublicEndpoint("POST", "/api/pay/callback/mock",
                    "模拟支付回调（签名校验）：第三方支付通道的异步回调入口，以 HMAC 签名 + 时间戳窗口鉴权，"
                            + "不依赖员工/访客令牌；只推进已出餐订单的模拟支付单，返回体仅含支付单号/订单号/状态"),
            new PublicEndpoint("GET", "/uploads/**", "菜品图片只读访问（I-04）：顾客端 <img> 无法携带令牌，"
                    + "且图片本身即公开展示内容；只映射 GET，落盘路径由服务端生成，防 ../ 穿越"),
            new PublicEndpoint("*", "/v3/api-docs/**", "接口文档数据"),
            new PublicEndpoint("*", "/swagger-ui/**", "接口文档 UI"),
            new PublicEndpoint("*", "/swagger-ui.html", "接口文档 UI 入口")
    );

    private final AntPathMatcher pathMatcher = new AntPathMatcher();
    private final JwtUtil jwtUtil;
    private final UserService userService;
    private final ObjectMapper objectMapper;

    public AuthenticationFilter(JwtUtil jwtUtil, UserService userService, ObjectMapper objectMapper) {
        this.jwtUtil = jwtUtil;
        this.userService = userService;
        this.objectMapper = objectMapper;
    }

    /** /api 闸门内需要放行的路径，供越权拦截器排除公开端点。 */
    public static String[] publicApiPatterns() {
        return PUBLIC_ENDPOINTS.stream()
                .map(PublicEndpoint::pathPattern)
                .filter(path -> path.startsWith(API_PREFIX))
                .toArray(String[]::new);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());

        if (!path.startsWith(API_PREFIX) || isPublic(request.getMethod(), path)) {
            chain.doFilter(request, response);
            return;
        }

        // CORS 预检不带 Authorization，交由 CorsFilter 与 MVC 处理
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            chain.doFilter(request, response);
            return;
        }

        String header = request.getHeader(AUTH_HEADER);
        if (header == null || !header.startsWith(BEARER)) {
            reject(response, "未登录或登录已过期");
            return;
        }

        try {
            Claims claims = jwtUtil.parse(header.substring(BEARER.length()).trim());
            boolean guest = jwtUtil.isGuest(claims);
            boolean customerPath = path.startsWith(CUSTOMER_PREFIX);

            // 两类令牌互不通用：按 scope 显式判断，不靠路径前缀放行。
            // 员工令牌（无 scope）进顾客端、访客令牌（scope=guest）进后台/收银/后厨，一律 403。
            if (guest != customerPath) {
                forbidden(response, guest
                        ? "访客令牌仅可用于顾客端"
                        : "顾客端接口仅接受访客令牌，请重新扫码");
                return;
            }

            if (guest) {
                GuestContext.set(new GuestContext.Guest(
                        jwtUtil.storeIdOf(claims), jwtUtil.tableIdOf(claims), jwtUtil.expiresAtMillis(claims)));
            } else {
                LoginUser user = userService.loadByUserId(jwtUtil.userIdOf(claims));
                user.setExpiresAt(jwtUtil.expiresAtMillis(claims));
                UserContext.set(user);
            }
        } catch (BizException e) {
            reject(response, e.getMessage());
            return;
        }

        try {
            chain.doFilter(request, response);
        } finally {
            // 过滤器在所有租户线程上统一清理，避免上下文泄漏到下一个请求
            UserContext.clear();
            GuestContext.clear();
        }
    }

    private boolean isPublic(String method, String path) {
        for (PublicEndpoint endpoint : PUBLIC_ENDPOINTS) {
            if (!"*".equals(endpoint.method()) && !endpoint.method().equalsIgnoreCase(method)) {
                continue;
            }
            if (pathMatcher.match(endpoint.pathPattern(), path)) {
                return true;
            }
        }
        return false;
    }

    private void reject(HttpServletResponse response, String message) throws IOException {
        ErrorCode code = ErrorCode.UNAUTHORIZED;
        write(response, code.getHttpStatus(), code.getCode(), message);
    }

    private void forbidden(HttpServletResponse response, String message) throws IOException {
        ErrorCode code = ErrorCode.FORBIDDEN;
        write(response, code.getHttpStatus(), code.getCode(), message);
    }

    private void write(HttpServletResponse response, int httpStatus, int code, String message) throws IOException {
        response.setStatus(httpStatus);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(Result.fail(code, message)));
    }

    /** 一条公开端点：HTTP 方法（* 表示任意）、路径模式、登记原因。 */
    public record PublicEndpoint(String method, String pathPattern, String reason) {
    }
}