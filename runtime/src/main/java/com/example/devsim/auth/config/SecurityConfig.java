package com.example.devsim.auth.config;

import com.example.devsim.api.ApiResponse;
import com.example.devsim.api.RequestIdFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/**
 * M2 security: stateless bearer-token auth. /api/auth/login and the public catalog
 * stay anonymous (docs §12.1); everything else requires authentication, fine-grained
 * role checks live in @PreAuthorize on controllers. WS handshakes are authorized by
 * AuthHandshakeInterceptor (browsers cannot set headers on WebSocket).
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@Profile("!cli")
public class SecurityConfig {

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http, TokenAuthFilter tokenAuthFilter,
                                           QaScopedTokenFilter qaScopedTokenFilter,
                                           com.example.devsim.tenant.config.TenantResolutionFilter tenantResolutionFilter,
                                           ObjectMapper objectMapper) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // SSE 的 ASYNC 二次分发：初始 REQUEST 已鉴权，异步分发线程无
                        // SecurityContext（TokenAuthFilter 是 OncePerRequestFilter 不重跑），
                        // 不重鉴权——否则 SseEmitter.complete() 的 re-dispatch 会在响应已
                        // 提交后抛 Access Denied（ADR-002 P3 实测）
                        .dispatcherTypeMatchers(jakarta.servlet.DispatcherType.ASYNC).permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/login").permitAll()
                        // ADR-003：开放注册（§19-1）
                        .requestMatchers(HttpMethod.POST, "/api/auth/register").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/tasks").permitAll()
                        // WS 握手鉴权在 AuthHandshakeInterceptor（浏览器 WS 无法设头）
                        .requestMatchers("/ws/**").permitAll()
                        // 内网 Context Gateway：QaScopedTokenFilter 自鉴权（只认轮次级
                        // scoped token，user token 同样 401）；该路径永不应对公网暴露
                        .requestMatchers("/internal/qa-context/**").permitAll()
                        .anyRequest().authenticated())
                .addFilterBefore(qaScopedTokenFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(tokenAuthFilter, UsernamePasswordAuthenticationFilter.class)
                // ADR-003：认证之后解析租户上下文（X-Tenant-Id + membership 校验）
                .addFilterAfter(tenantResolutionFilter, TokenAuthFilter.class)
                .exceptionHandling(eh -> eh
                        .authenticationEntryPoint((req, res, ex) ->
                                writeError(objectMapper, req, res, 401, "AUTH_REQUIRED", "Authentication required"))
                        .accessDeniedHandler((req, res, ex) ->
                                writeError(objectMapper, req, res, 403, "AUTH_FORBIDDEN", "Insufficient permissions")))
                .build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    private static void writeError(ObjectMapper objectMapper, HttpServletRequest request,
                                   HttpServletResponse response, int status, String code, String message)
            throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        var body = new ApiResponse.ApiError(new ApiResponse.ErrorBody(code, message, null),
                RequestIdFilter.current(request), Instant.now());
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }
}
