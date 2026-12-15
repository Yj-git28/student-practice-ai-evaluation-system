package org.example.backend.security;

import org.example.backend.chat.ws.ChatHandshakeInterceptor;
import org.example.backend.config.CorsConfig;

import tools.jackson.databind.ObjectMapper;
import org.example.backend.common.R;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableMethodSecurity   // Spring Security 6/7 用这个，@EnableGlobalMethodSecurity 已废弃
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;
    private final ObjectMapper objectMapper;

    public SecurityConfig(JwtAuthFilter jwtAuthFilter, ObjectMapper objectMapper) {
        this.jwtAuthFilter = jwtAuthFilter;
        this.objectMapper = objectMapper;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> {})   // 复用已有的 CorsConfig
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // /error 必须放行：容器把异常转发到 /error 时若是 401，
                        // 所有 500 都会被伪装成“未登录”，前端永远看不到真实错误
                        .requestMatchers("/api/auth/login",
                                "/api/auth/captcha",     // 图形人机验证码：登录前就要能取，必须匿名放行
                                "/api/auth/email/send",
                                "/api/auth/login/email",
                                "/api/auth/register",
                                "/api/auth/register/email/send",
                                "/api/auth/forgot/reset",
                                // WebSocket 握手：鉴权在 ChatHandshakeInterceptor 内基于 query token 完成
                                "/ws/**",
                                "/test", "/api/test", "/error").permitAll()
                        .anyRequest().authenticated()     // ① 兜底：必须登录
                )
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((req, res, e) -> write(res, HttpStatus.UNAUTHORIZED.value(), "未登录或登录已过期"))
                        .accessDeniedHandler((req, res, e) -> write(res, HttpStatus.FORBIDDEN.value(), "没有访问权限"))
                )
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    private void write(jakarta.servlet.http.HttpServletResponse res, int code, String msg) throws java.io.IOException {
        res.setStatus(code);
        res.setContentType("application/json;charset=UTF-8");
        res.getWriter().write(objectMapper.writeValueAsString(R.fail(code, msg)));
    }
}