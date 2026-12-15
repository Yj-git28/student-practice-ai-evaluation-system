package org.example.backend.analytics.screen;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * 注册大屏 WebSocket 端点 /ws/screen。
 * 与聊天 /ws/chat 并存：Spring 会把所有 WebSocketConfigurer 的注册合并。
 */
@Configuration
public class ScreenWebSocketConfig implements WebSocketConfigurer {

    private final ScreenWebSocketHandler handler;
    private final ScreenHandshakeInterceptor interceptor;

    public ScreenWebSocketConfig(ScreenWebSocketHandler handler, ScreenHandshakeInterceptor interceptor) {
        this.handler = handler;
        this.interceptor = interceptor;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ws/screen")
                .addInterceptors(interceptor)
                .setAllowedOrigins("*");
    }
}
