package com.example.devsim.auth.api;

import com.example.devsim.api.ApiResponse;
import com.example.devsim.auth.application.AuthService;
import com.example.devsim.auth.infrastructure.AppUserEntity;
import com.example.devsim.tenant.application.TenantService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Auth endpoints (M2): login issues an opaque bearer token. ADR-003: 开放注册 + 工作空间列表。 */
@RestController
@RequestMapping("/api/auth")
@Profile("!cli")
public class AuthController {

    private final AuthService authService;
    private final TenantService tenantService;

    public AuthController(AuthService authService, TenantService tenantService) {
        this.authService = authService;
        this.tenantService = tenantService;
    }

    @PostMapping("/login")
    public ApiResponse<LoginResponse> login(@RequestBody LoginRequest body, HttpServletRequest request) {
        AuthService.LoginResult result = authService.login(body.username(), body.password());
        return ApiResponse.of(toResponse(result), request);
    }

    /** 开放注册（§19-1）：注册即建个人空间并直接登录。 */
    @PostMapping("/register")
    public ApiResponse<LoginResponse> register(@RequestBody RegisterRequest body,
                                               HttpServletRequest request) {
        AuthService.LoginResult result = authService.register(body.username(), body.password(),
                body.displayName(), body.email());
        return ApiResponse.of(toResponse(result), request);
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout(@RequestHeader(value = "Authorization", required = false) String authorization,
                                    HttpServletRequest request) {
        authService.logout(extractToken(authorization));
        return ApiResponse.of(null, request);
    }

    /** 当前身份 + 可访问工作空间列表（§11.1：登录后前端据此渲染空间切换入口）。 */
    @GetMapping("/me")
    public ApiResponse<UserView> me(HttpServletRequest request) {
        String username = SecurityContextHolder.getContext().getAuthentication().getName();
        AppUserEntity user = authService.resolveUser(username);
        return ApiResponse.of(toView(user), request);
    }

    public static String extractToken(String authorization) {
        return authorization != null && authorization.startsWith("Bearer ")
                ? authorization.substring(7).trim() : null;
    }

    private LoginResponse toResponse(AuthService.LoginResult result) {
        return new LoginResponse(result.token(), result.expiresAt(), toView(result.user()));
    }

    private UserView toView(AppUserEntity user) {
        return new UserView(user.getUsername(), user.getRole(),
                user.getDisplayName() != null ? user.getDisplayName() : user.getUsername(),
                tenantService.workspacesOf(user.getId()).stream().map(WorkspaceView::of).toList());
    }

    public record LoginRequest(String username, String password) {
    }

    public record RegisterRequest(String username, String password, String displayName, String email) {
    }

    public record LoginResponse(String token, Instant expiresAt, UserView user) {
    }

    public record WorkspaceView(UUID tenantId, String code, String name, String type,
                                List<String> roleCodes) {
        static WorkspaceView of(TenantService.WorkspaceView w) {
            return new WorkspaceView(w.tenantId(), w.code(), w.name(), w.type(), w.roleCodes());
        }
    }

    public record UserView(String username, String role, String displayName,
                           List<WorkspaceView> workspaces) {
    }
}
