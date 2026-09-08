package com.example.devsim.auth.application;

import com.example.devsim.auth.infrastructure.AppUserEntity;
import com.example.devsim.auth.infrastructure.AppUserRepository;
import com.example.devsim.auth.infrastructure.AuthSessionEntity;
import com.example.devsim.auth.infrastructure.AuthSessionRepository;
import com.example.devsim.shared.error.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * Opaque-token session auth (M2): bcrypt password check, revocable session rows,
 * no key management. JWT/refresh tokens are deliberately deferred.
 */
@Service
@Profile("!cli")
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final AppUserRepository users;
    private final AuthSessionRepository sessions;
    private final PasswordEncoder passwordEncoder;
    private final com.example.devsim.tenant.application.TenantService tenantService;
    private final Duration sessionTtl;
    private final SecureRandom random = new SecureRandom();

    public AuthService(AppUserRepository users, AuthSessionRepository sessions,
                       PasswordEncoder passwordEncoder,
                       com.example.devsim.tenant.application.TenantService tenantService,
                       @Value("${devsim.auth.session-ttl:12h}") String sessionTtl) {
        this.users = users;
        this.sessions = sessions;
        this.passwordEncoder = passwordEncoder;
        this.tenantService = tenantService;
        this.sessionTtl = Duration.parse("PT" + sessionTtl);
    }

    @Transactional
    public LoginResult login(String username, String password) {
        AppUserEntity user = users.findByUsername(username)
                .filter(u -> !u.isDisabled())
                .filter(u -> passwordEncoder.matches(password, u.getPasswordHash()))
                .orElseThrow(() -> ApiException.unauthorized("AUTH_INVALID_CREDENTIALS", "Invalid username or password"));
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        Instant expiresAt = Instant.now().plus(sessionTtl);
        sessions.save(new AuthSessionEntity(token, user.getId(), expiresAt));
        log.info("User {} logged in (role {})", username, user.getRole());
        return new LoginResult(token, expiresAt, user);
    }

    @Transactional
    public void logout(String token) {
        if (token != null) {
            sessions.deleteById(token);
        }
    }

    /** Resolves a bearer token to a live user; empty when unknown/expired/disabled. */
    public Optional<AppUserEntity> resolve(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        return sessions.findById(token.trim())
                .filter(s -> s.getExpiresAt().isAfter(Instant.now()))
                .flatMap(s -> users.findById(s.getUserId()))
                .filter(u -> !u.isDisabled());
    }

    /** Loads the user behind an already-authenticated principal name. */
    public AppUserEntity resolveUser(String username) {
        return users.findByUsername(username)
                .filter(u -> !u.isDisabled())
                .orElseThrow(() -> ApiException.unauthorized("AUTH_INVALID_CREDENTIALS", "Unknown or disabled user"));
    }

    /**
     * 开放注册（ADR-003 P4 / 设计文档 §19-1）：创建全局身份 + 自动供给个人租户
     * （§6.1），随后直接登录（与 login 同一事务语义：先建号再发会话）。
     */
    @Transactional
    public LoginResult register(String username, String password, String displayName, String email) {
        if (username == null || username.isBlank() || username.length() > 64) {
            throw ApiException.badRequest("AUTH_USERNAME_INVALID", "username is required (<=64 chars)");
        }
        if (password == null || password.length() < 8) {
            throw ApiException.badRequest("AUTH_PASSWORD_WEAK", "password must be at least 8 chars");
        }
        users.findByUsername(username).ifPresent(u -> {
            throw new ApiException("AUTH_USERNAME_TAKEN", org.springframework.http.HttpStatus.CONFLICT,
                    "Username already taken", null);
        });
        if (email != null && !email.isBlank()) {
            users.findByEmail(email).ifPresent(u -> {
                throw new ApiException("AUTH_EMAIL_TAKEN", org.springframework.http.HttpStatus.CONFLICT,
                        "Email already registered", null);
            });
        }
        // 旧全局角色列在切换节点前保留（ADR-003 D6）；新用户给最低权限 STUDENT，
        // 实际权限由个人空间 membership_role（PERSONAL_OWNER + LEARNER）决定
        AppUserEntity user = new AppUserEntity(UUID.randomUUID(), username,
                passwordEncoder.encode(password), "STUDENT",
                displayName == null || displayName.isBlank() ? username : displayName);
        if (email != null && !email.isBlank()) {
            user.setEmail(email);
        }
        users.save(user);
        tenantService.provisionPersonalWorkspace(user, "LEARNER");
        log.info("User {} registered with personal workspace", username);
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        Instant expiresAt = Instant.now().plus(sessionTtl);
        sessions.save(new AuthSessionEntity(token, user.getId(), expiresAt));
        return new LoginResult(token, expiresAt, user);
    }

    /** Periodic cleanup of expired sessions. */
    @Scheduled(fixedDelayString = "${devsim.auth.session-purge-interval-ms:600000}")
    @Transactional
    public void purgeExpiredSessions() {
        int removed = sessions.deleteExpired(Instant.now());
        if (removed > 0) {
            log.info("Purged {} expired auth sessions", removed);
        }
    }

    public record LoginResult(String token, Instant expiresAt, AppUserEntity user) {
    }
}
