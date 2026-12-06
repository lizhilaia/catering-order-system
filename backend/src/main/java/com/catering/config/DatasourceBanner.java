package com.catering.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 启动时把实际连接的库名打在日志首行，便于跑测试或演示前确认没连错库
 * （契约测试必须落 catering_order_test，开发库只允许 init_data 与手工验证写入）。
 * <p>
 * 只输出库名：不打印连接串、账号、密码、主机。非 dev 环境（如 prod）降到 debug，不主动暴露部署细节。
 */
@Slf4j
@Component
public class DatasourceBanner {

    private final String databaseName;
    private final boolean verbose;

    public DatasourceBanner(@Value("${spring.datasource.url}") String url,
                            Environment environment) {
        this.databaseName = parseDatabaseName(url);
        this.verbose = environment.matchesProfiles("!prod");
    }

    @EventListener(ApplicationReadyEvent.class)
    public void logDatabase() {
        if (verbose) {
            log.warn("=== 连接数据库: {} ===", databaseName);
        } else {
            log.debug("=== 连接数据库: {} ===", databaseName);
        }
    }

    /** 只截取 JDBC URL 最后一段库名；解析失败时返回 unknown，绝不回退到打印原始 URL。 */
    static String parseDatabaseName(String url) {
        if (url == null || url.isBlank()) {
            return "unknown";
        }
        int query = url.indexOf('?');
        String withoutQuery = query >= 0 ? url.substring(0, query) : url;
        int slash = withoutQuery.lastIndexOf('/');
        if (slash < 0 || slash == withoutQuery.length() - 1) {
            return "unknown";
        }
        return withoutQuery.substring(slash + 1);
    }
}