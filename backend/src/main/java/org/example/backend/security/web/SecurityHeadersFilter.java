package org.example.backend.security.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 统一安全响应头（安全验收点⑤：XSS / 点击劫持 / MIME 嗅探的服务端防线）。
 *
 * 这些头是"即使业务代码写错也兜得住"的最后一道闸：
 *   - X-Content-Type-Options: nosniff   → 浏览器不许猜类型，上传的 .txt 不会被当 HTML 执行；
 *   - X-Frame-Options / CSP frame-ancestors → 防点击劫持（别人用 iframe 套我们的页面钓鱼）；
 *   - Content-Security-Policy: script-src 'self' → 即使有注入点，内联脚本也执行不了；
 *   - Referrer-Policy: no-referrer      → 跨站跳转不泄露带 token 的完整 URL；
 *   - Permissions-Policy                → 关掉不需要的摄像头/麦克风/定位权限。
 */
@Component
public class SecurityHeadersFilter extends OncePerRequestFilter {

    /** 后端只服务 JSON/文件，不需要任何内联脚本，因此 CSP 可以收得很紧 */
    private static final String CSP = String.join("; ",
            "default-src 'self'",
            "script-src 'self'",
            "style-src 'self' 'unsafe-inline'",
            "img-src 'self' data: blob: https:",
            "font-src 'self' data:",
            "connect-src 'self' https: wss: http: ws:",
            "frame-ancestors 'self'",
            "base-uri 'self'",
            "form-action 'self'",
            "object-src 'none'");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "SAMEORIGIN");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Permissions-Policy", "geolocation=(), microphone=(), camera=()");
        response.setHeader("Content-Security-Policy", CSP);
        // 明确声明不启用旧版浏览器不安全的 XSS 审计器（避免其自身引入反射型 XSS 漏洞）
        response.setHeader("X-XSS-Protection", "0");
        filterChain.doFilter(request, response);
    }
}
