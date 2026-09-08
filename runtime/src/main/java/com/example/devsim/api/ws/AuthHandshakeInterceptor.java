package com.example.devsim.api.ws;

import com.example.devsim.auth.application.AuthService;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.tenant.application.TenantContext;
import com.example.devsim.tenant.application.TenantService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * WS handshake auth (browsers cannot set headers on WebSocket, so the token rides
 * as ?token= query param). On success the username/role land in session attributes;
 * handlers then enforce instance ownership. TODO: move the token to a subprotocol
 * or cookie to keep it out of access logs.
 * ADR-003：工作空间同样经 ?tenant= 声明（与 ?token= 同一先例），握手时校验
 * ACTIVE membership——WS 长连接期间的租户身份固化在握手时刻（§11.2：请求级
 * 校验不覆盖长连接，切换工作空间需重建连接）。
 */
@Component
@Profile("!cli")
public class AuthHandshakeInterceptor implements HandshakeInterceptor {

    private static final Logger log = LoggerFactory.getLogger(AuthHandshakeInterceptor.class);

    public static final String ATTR_USERNAME = "devsim.username";
    public static final String ATTR_ROLE = "devsim.role";
    public static final String ATTR_TENANT_ID = "devsim.tenantId";

    /** Roles allowed to observe (not operate) other users' instances. */
    private static final Set<String> OBSERVER_ROLES = Set.of("INSTRUCTOR", "PLATFORM_ADMIN");

    private final AuthService authService;
    private final TenantService tenantService;

    public AuthHandshakeInterceptor(AuthService authService, TenantService tenantService) {
        this.authService = authService;
        this.tenantService = tenantService;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        String token = null;
        String tenantParam = null;
        if (request instanceof ServletServerHttpRequest servlet) {
            token = servlet.getServletRequest().getParameter("token");
            tenantParam = servlet.getServletRequest().getParameter("tenant");
        }
        var user = authService.resolve(token);
        if (user.isEmpty()) {
            reject(response);
            log.warn("WS handshake rejected: invalid token from {}", request.getRemoteAddress());
            return false;
        }
        UUID requestedTenant = null;
        if (tenantParam != null && !tenantParam.isBlank()) {
            try {
                requestedTenant = UUID.fromString(tenantParam.trim());
            } catch (IllegalArgumentException e) {
                reject(response);
                log.warn("WS handshake rejected: malformed tenant param from {}", request.getRemoteAddress());
                return false;
            }
        }
        TenantContext ctx;
        try {
            ctx = tenantService.resolveContext(user.get(), requestedTenant);
        } catch (ApiException e) {
            reject(response);
            log.warn("WS handshake rejected: tenant not accessible for {} ({})",
                    user.get().getUsername(), e.code());
            return false;
        }
        attributes.put(ATTR_USERNAME, user.get().getUsername());
        attributes.put(ATTR_ROLE, user.get().getRole());
        attributes.put(ATTR_TENANT_ID, ctx.tenantId());
        return true;
    }

    private static void reject(ServerHttpResponse response) {
        if (response instanceof ServletServerHttpResponse servlet) {
            servlet.getServletResponse().setStatus(HttpStatus.FORBIDDEN.value());
        }
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
    }

    /** Owner or observer-role access check shared by the WS handlers. */
    public static boolean canAccess(Map<String, Object> attributes, TaskInstanceEntity instance) {
        Object username = attributes.get(ATTR_USERNAME);
        Object role = attributes.get(ATTR_ROLE);
        if (username == null || !sameWorkspace(attributes, instance, role)) {
            return false;
        }
        return instance.getUserId().equals(username)
                || role != null && OBSERVER_ROLES.contains(role.toString());
    }

    /** Interactive write access (terminal PTY): owner or platform admin only. */
    public static boolean canOperate(Map<String, Object> attributes, TaskInstanceEntity instance) {
        Object username = attributes.get(ATTR_USERNAME);
        Object role = attributes.get(ATTR_ROLE);
        if (username == null || !sameWorkspace(attributes, instance, role)) {
            return false;
        }
        return instance.getUserId().equals(username) || "PLATFORM_ADMIN".equals(role);
    }

    /** ADR-003：实例必须属于握手时声明的工作空间（平台管理员跨租户管理豁免）。 */
    private static boolean sameWorkspace(Map<String, Object> attributes, TaskInstanceEntity instance,
                                         Object role) {
        if (role != null && "PLATFORM_ADMIN".equals(role.toString())) {
            return true;
        }
        Object tenantId = attributes.get(ATTR_TENANT_ID);
        return tenantId != null && tenantId.equals(instance.getTenantId());
    }
}
