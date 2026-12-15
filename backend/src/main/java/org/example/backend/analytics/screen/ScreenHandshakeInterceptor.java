package org.example.backend.analytics.screen;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import org.example.backend.security.JwtService;
import org.example.backend.security.LoginUser;
import org.example.backend.system.service.PermissionService;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.util.Map;

/**
 * 大屏 WebSocket 握手鉴权，复用聊天那套思路：握手 URL 上带 ?token=JWT。
 * 解析失败直接拒绝握手——浏览器会走到 onerror/onclose，
 * 前端据此显示"已断开"，而不是假装连上了（拒绝"假连接"）。
 */
@Component
public class ScreenHandshakeInterceptor implements HandshakeInterceptor {

    private final JwtService jwtService;
    private final PermissionService permissionService;

    public ScreenHandshakeInterceptor(JwtService jwtService, PermissionService permissionService) {
        this.jwtService = jwtService;
        this.permissionService = permissionService;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        String token = extractToken(request.getURI().toString());
        if (token == null || token.isBlank()) return false;
        try {
            Claims claims = jwtService.parse(token);
            Long userId = Long.valueOf(claims.getSubject());
            LoginUser loginUser = permissionService.buildLoginUser(userId);
            if (loginUser == null) return false;
            attributes.put("loginUser", loginUser);
            // 管理员可以用 ?role=teacher/student 切换演示视角；其他角色传了也无效
            String role = extractParam(request.getURI().toString(), "role");
            if (role != null && "ADMIN".equalsIgnoreCase(loginUser.getRoleCode())) {
                String r = role.toUpperCase();
                if (java.util.List.of("ADMIN", "TEACHER", "STUDENT").contains(r)) {
                    attributes.put("screenRole", r);
                }
            }
            return true;
        } catch (RuntimeException e) {
            // JwtException / 非法 userId / 用户被删，都按"握手失败"处理
            return false;
        }
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
        // no-op
    }

    private String extractToken(String uri) {
        return extractParam(uri, "token");
    }

    private String extractParam(String uri, String name) {
        int idx = uri.indexOf('?');
        if (idx < 0) return null;
        for (String pair : uri.substring(idx + 1).split("&")) {
            if (pair.startsWith(name + "=")) return pair.substring(name.length() + 1);
        }
        return null;
    }
}
