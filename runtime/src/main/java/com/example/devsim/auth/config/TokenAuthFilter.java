package com.example.devsim.auth.config;

import com.example.devsim.auth.application.AuthService;
import com.example.devsim.auth.api.AuthController;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/** Bearer-token authentication: loads the session user into the SecurityContext. */
@Component
@Profile("!cli")
public class TokenAuthFilter extends OncePerRequestFilter {

    private final AuthService authService;

    /**
     * 答疑 SSE 事件路径（ADR-002 P3）：EventSource 不能设 Authorization header，
     * 仅此路径放行 ?token= query 参数（沿用 WS 握手先例，README 已知限制）。
     */
    private static final java.util.regex.Pattern QA_SSE_PATH = java.util.regex.Pattern.compile(
            "^/api/task-instances/[^/]+/qa/turns/[^/]+/events$");

    public TokenAuthFilter(AuthService authService) {
        this.authService = authService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = AuthController.extractToken(request.getHeader("Authorization"));
        if (token == null && QA_SSE_PATH.matcher(request.getRequestURI()).matches()) {
            token = request.getParameter("token");
        }
        if (token != null) {
            authService.resolve(token).ifPresent(user -> {
                var auth = new UsernamePasswordAuthenticationToken(user.getUsername(), null,
                        List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole())));
                SecurityContextHolder.getContext().setAuthentication(auth);
            });
        }
        chain.doFilter(request, response);
    }
}
