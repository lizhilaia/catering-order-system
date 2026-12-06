package com.catering.config;

import com.catering.security.AuthenticationFilter;
import com.catering.security.GuestScopeInterceptor;
import com.catering.security.JwtUtil;
import com.catering.security.StoreScopeInterceptor;
import com.catering.service.UserService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Web 层配置：CORS、认证闸门与越权拦截器。
 * <p>
 * 认证口径为「默认拒绝 + 白名单」：{@code /api/**} 下除 {@link AuthenticationFilter#PUBLIC_ENDPOINTS}
 * 登记在案的端点外一律要求令牌，未登记路径在无令牌时返回 401，不再逐个登记受保护前缀。
 * 公开端点清单是唯一来源，新增公开端点须同时改它、README 7.1 与交接卡。
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    /** 越权拦截器按默认拒绝覆盖全部 /api 路径，公开端点排除在外。 */
    static final String[] API_PATHS = {"/api/**"};

    /** 顾客端路径：由访客令牌保护，与员工端权限点体系分开。 */
    static final String[] CUSTOMER_PATHS = {"/api/customer/**"};

    private final JwtUtil jwtUtil;
    private final UserService userService;
    private final ObjectMapper objectMapper;
    private final OriginPolicy originPolicy;
    private final Path uploadRoot;

    public WebConfig(JwtUtil jwtUtil, UserService userService, ObjectMapper objectMapper,
                     OriginPolicy originPolicy, @Value("${upload.dir:uploads}") String uploadDir) {
        this.jwtUtil = jwtUtil;
        this.userService = userService;
        this.objectMapper = objectMapper;
        this.originPolicy = originPolicy;
        this.uploadRoot = Paths.get(uploadDir).toAbsolutePath().normalize();
    }

    /** 认证闸门必须在 MVC 之前执行，否则未匹配路径会先被 404 吞掉、跳过鉴权。 */
    @Bean
    public FilterRegistrationBean<AuthenticationFilter> authenticationFilter() {
        FilterRegistrationBean<AuthenticationFilter> registration =
                new FilterRegistrationBean<>(new AuthenticationFilter(jwtUtil, userService, objectMapper));
        registration.addUrlPatterns("/api/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        // 白名单只有一份：WebSocket 握手（WebSocketConfig）也读同一个 cors.allowed-origin-patterns
        registry.addMapping("/api/**")
                .allowedOriginPatterns(originPolicy.patterns())
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .allowCredentials(true)
                .maxAge(3600);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 员工端：权限点判定 + 门店参数比对。顾客端单独走 GuestScopeInterceptor。
        registry.addInterceptor(new StoreScopeInterceptor())
                .addPathPatterns(API_PATHS)
                .excludePathPatterns(AuthenticationFilter.publicApiPatterns())
                .excludePathPatterns(CUSTOMER_PATHS);

        // 顾客端：只要求访客上下文，并拒绝任何 storeId 传参。公开的 guest-token 不在此列——
        // 它不需要访客令牌（正是换令牌的入口），若被挂上会因上下文缺失而 403。
        registry.addInterceptor(new GuestScopeInterceptor())
                .addPathPatterns(CUSTOMER_PATHS)
                .excludePathPatterns(AuthenticationFilter.publicApiPatterns());
    }

    /**
     * 菜品图片只读映射：{@code /uploads/**} → 本地 uploads 根目录。
     * <p>
     * 用 Spring 内置的 PathResourceResolver（ResourceHttpRequestHandler 的默认解析器）：它会把解析结果
     * 限制在 root 之内，{@code ../} 之类逃逸路径解析后落在 root 外即返回 404，不会读到磁盘上的其他文件。
     * 只映射 GET 语义的静态资源，不存在写入通道。
     */
    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        String location = uploadRoot.toUri().toString();
        if (!location.endsWith("/")) {
            location = location + "/";
        }
        registry.addResourceHandler("/uploads/**")
                .addResourceLocations(location)
                .setCachePeriod(3600);
    }
}