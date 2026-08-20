package com.example.devsim.api.ws;

import com.example.devsim.auth.application.AuthService;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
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

/**
 * WS handshake auth (browsers cannot set headers on WebSocket, so the token rides
 * as ?token= query param). On success the username/role land in session attributes;
 * handlers then enforce instance ownership. TODO: move the token to a subprotocol
 * or cookie to keep it out of access logs.
 */
@Component
@Profile("!cli")
public class AuthHandshakeInterceptor implements HandshakeInterceptor {

    private static final Logger log = LoggerFactory.getLogger(AuthHandshakeInterceptor.class);

    public static final String ATTR_USERNAME = "devsim.username";
    public static final String ATTR_ROLE = "devsim.role";

    /** Roles allowed to observe (not operate) other users' instances. */
    private static final Set<String> OBSERVER_ROLES = Set.of("INSTRUCTOR", "PLATFORM_ADMIN");

    private final AuthService authService;

    public AuthHandshakeInterceptor(AuthService authService) {
        this.authService = authService;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        String token = null;
        if (request instanceof ServletServerHttpRequest servlet) {
            token = servlet.getServletRequest().getParameter("token");
        }
        var user = authService.resolve(token);
        if (user.isEmpty()) {
            if (response instanceof ServletServerHttpResponse servlet) {
                servlet.getServletResponse().setStatus(HttpStatus.FORBIDDEN.value());
            }
            log.warn("WS handshake rejected: invalid token from {}", request.getRemoteAddress());
            return false;
        }
        attributes.put(ATTR_USERNAME, user.get().getUsername());
        attributes.put(ATTR_ROLE, user.get().getRole());
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
    }

    /** Owner or observer-role access check shared by the WS handlers. */
    public static boolean canAccess(Map<String, Object> attributes, TaskInstanceEntity instance) {
        Object username = attributes.get(ATTR_USERNAME);
        Object role = attributes.get(ATTR_ROLE);
        if (username == null) {
            return false;
        }
        return instance.getUserId().equals(username)
                || role != null && OBSERVER_ROLES.contains(role.toString());
    }

    /** Interactive write access (terminal PTY): owner or platform admin only. */
    public static boolean canOperate(Map<String, Object> attributes, TaskInstanceEntity instance) {
        Object username = attributes.get(ATTR_USERNAME);
        Object role = attributes.get(ATTR_ROLE);
        if (username == null) {
            return false;
        }
        return instance.getUserId().equals(username) || "PLATFORM_ADMIN".equals(role);
    }
}
