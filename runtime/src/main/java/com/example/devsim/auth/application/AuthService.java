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
    private final Duration sessionTtl;
    private final SecureRandom random = new SecureRandom();

    public AuthService(AppUserRepository users, AuthSessionRepository sessions,
                       PasswordEncoder passwordEncoder,
                       @Value("${devsim.auth.session-ttl:12h}") String sessionTtl) {
        this.users = users;
        this.sessions = sessions;
        this.passwordEncoder = passwordEncoder;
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
