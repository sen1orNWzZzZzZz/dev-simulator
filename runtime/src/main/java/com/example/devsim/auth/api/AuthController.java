package com.example.devsim.auth.api;

import com.example.devsim.api.ApiResponse;
import com.example.devsim.auth.application.AuthService;
import com.example.devsim.auth.infrastructure.AppUserEntity;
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

/** Auth endpoints (M2): login issues an opaque bearer token. */
@RestController
@RequestMapping("/api/auth")
@Profile("!cli")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/login")
    public ApiResponse<LoginResponse> login(@RequestBody LoginRequest body, HttpServletRequest request) {
        AuthService.LoginResult result = authService.login(body.username(), body.password());
        return ApiResponse.of(toResponse(result), request);
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout(@RequestHeader(value = "Authorization", required = false) String authorization,
                                    HttpServletRequest request) {
        authService.logout(extractToken(authorization));
        return ApiResponse.of(null, request);
    }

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

    private static LoginResponse toResponse(AuthService.LoginResult result) {
        return new LoginResponse(result.token(), result.expiresAt(), toView(result.user()));
    }

    private static UserView toView(AppUserEntity user) {
        return new UserView(user.getUsername(), user.getRole(),
                user.getDisplayName() != null ? user.getDisplayName() : user.getUsername());
    }

    public record LoginRequest(String username, String password) {
    }

    public record LoginResponse(String token, Instant expiresAt, UserView user) {
    }

    public record UserView(String username, String role, String displayName) {
    }
}
