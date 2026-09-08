package com.example.devsim.tenant.config;

import com.example.devsim.api.ApiResponse;
import com.example.devsim.api.RequestIdFilter;
import com.example.devsim.auth.application.AuthService;
import com.example.devsim.auth.infrastructure.AppUserEntity;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.tenant.application.TenantContext;
import com.example.devsim.tenant.application.TenantService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

/**
 * 租户上下文解析（ADR-003 P2 / 设计文档 §9.3）：TokenAuthFilter 之后执行。
 * 已认证请求的当前工作空间来自 X-Tenant-Id 头（SSE/WS 等无法设头的路径用
 * ?tenant= query 参数，与 ?token= 同一先例），缺省回退到用户个人租户。
 * 客户端声明的租户一律经 ACTIVE membership + ACTIVE 租户双重校验，不信任裸值。
 * 解析结果绑定 TenantContext（请求线程 ThreadLocal），finally 清理。
 */
@Component
@Profile("!cli")
public class TenantResolutionFilter extends OncePerRequestFilter {

    public static final String TENANT_HEADER = "X-Tenant-Id";
    public static final String TENANT_PARAM = "tenant";

    private final AuthService authService;
    private final TenantService tenantService;
    private final ObjectMapper objectMapper;

    public TenantResolutionFilter(AuthService authService, TenantService tenantService,
                                  ObjectMapper objectMapper) {
        this.authService = authService;
        this.tenantService = tenantService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || "anonymousUser".equals(auth.getPrincipal())) {
            chain.doFilter(request, response);
            return;
        }
        try {
            AppUserEntity user = authService.resolveUser(auth.getName());
            TenantContext.set(tenantService.resolveContext(user, requestedTenant(request)));
        } catch (ApiException e) {
            writeError(request, response, e.status().value(), e.code(), e.getMessage());
            return;
        }
        try {
            chain.doFilter(request, response);
        } finally {
            TenantContext.clear();
        }
    }

    private UUID requestedTenant(HttpServletRequest request) {
        String raw = request.getHeader(TENANT_HEADER);
        if (raw == null || raw.isBlank()) {
            raw = request.getParameter(TENANT_PARAM);
        }
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("TENANT_ID_INVALID", "X-Tenant-Id must be a UUID");
        }
    }

    private void writeError(HttpServletRequest request, HttpServletResponse response,
                            int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        var body = new ApiResponse.ApiError(new ApiResponse.ErrorBody(code, message, null),
                RequestIdFilter.current(request), Instant.now());
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }
}
