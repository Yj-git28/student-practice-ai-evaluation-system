package org.example.backend.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Arrays;

/**
 * 跨域配置（安全验收点⑤：CSRF 相关）。
 *
 * 原来的写法是 allowedOriginPatterns("*") + allowCredentials(true)：
 * 这等于告诉浏览器"任何站点都可以带着凭证跨域调我的接口"，把浏览器侧的 CSRF 防线交了出去。
 * 现在改成白名单：
 *   - 来源列表由 app.cors.allowed-origins 配置（默认本地 5173/8080 等开发地址）；
 *   - 生产部署时用环境变量 CORS_ALLOWED_ORIGINS 指定真实域名；
 *   - 本项目的鉴权是 Authorization: Bearer 而不是 Cookie，CSRF 风险本来就低，
 *     但"低风险"不等于"允许任意来源"，这条配置仍然必须收紧。
 */
@Configuration
public class CorsConfig implements WebMvcConfigurer {

    private static final Logger log = LoggerFactory.getLogger(CorsConfig.class);

    @Value("${app.cors.allowed-origins:http://localhost:5173,http://127.0.0.1:5173}")
    private String allowedOrigins;

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        String[] origins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);

        if (origins.length == 0) {
            // 一个都没配就不要放开跨域：宁可前端报错，也不要敞开大门
            log.warn("app.cors.allowed-origins 为空，跨域请求将全部被拒绝");
            return;
        }
        log.info("CORS 白名单：{}", String.join(", ", origins));

        registry.addMapping("/**")
                .allowedOrigins(origins)
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("Authorization", "Content-Type", "X-Requested-With", "Accept")
                .exposedHeaders("Content-Disposition")
                .allowCredentials(true)
                .maxAge(3600);
    }
}
