package com.example.devsim.auth.config;

import com.example.devsim.api.ApiResponse;
import com.example.devsim.api.RequestIdFilter;
import com.example.devsim.runtime.application.qa.QaScopedTokenService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/**
 * 内网 Context Gateway 鉴权（ADR-002 P3 / D2）：/internal/qa-context/** 只接受
 * 轮次级 scoped token——user token 在此同样 401（sidecar 与用户凭据完全隔离）。
 * 解析出的 {@link QaScopedTokenService.QaScope} 存 request attribute（{@link #SCOPE_ATTRIBUTE}），
 * 实例身份只从这里来，永不读 request body。
 */
@Component
@Profile("!cli")
public class QaScopedTokenFilter extends OncePerRequestFilter {

    public static final String SCOPE_ATTRIBUTE = "devsim.qa.scope";
    private static final String PROTECTED_PREFIX = "/internal/qa-context/";

    private final QaScopedTokenService tokenService;
    private final ObjectMapper objectMapper;

    public QaScopedTokenFilter(QaScopedTokenService tokenService, ObjectMapper objectMapper) {
        this.tokenService = tokenService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith(PROTECTED_PREFIX);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        String token = header != null && header.startsWith("Bearer ") ? header.substring(7) : null;
        var scope = tokenService.resolve(token);
        if (scope.isEmpty()) {
            response.setStatus(401);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            var body = new ApiResponse.ApiError(
                    new ApiResponse.ErrorBody("QA_SCOPED_TOKEN_INVALID",
                            "Valid turn-scoped token required", null),
                    RequestIdFilter.current(request), Instant.now());
            response.getWriter().write(objectMapper.writeValueAsString(body));
            return;
        }
        request.setAttribute(SCOPE_ATTRIBUTE, scope.get());
        chain.doFilter(request, response);
    }
}
