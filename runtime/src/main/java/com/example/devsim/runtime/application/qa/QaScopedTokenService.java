package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.infrastructure.QaSessionEntity;
import com.example.devsim.runtime.infrastructure.QaSessionRepository;
import com.example.devsim.runtime.infrastructure.QaTurnEntity;
import com.example.devsim.runtime.infrastructure.QaTurnRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * scoped token 服务（ADR-002 P3 / D2）：sidecar 回调 Context Gateway 的唯一凭据。
 * 明文只在 Runtime→sidecar 的 POST body 出现一次；库里只存 sha256。
 * 校验 = hash 匹配 AND 轮次仍 RUNNING AND 未过期——终态即隐式吊销。
 * 实例身份只从 token 解析（模型/request body 永不提供），这是多任务隔离的根基。
 */
@Service
@Profile("!cli")
public class QaScopedTokenService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final QaTurnRepository turns;
    private final QaSessionRepository sessions;
    private final Duration tokenTtl;

    public QaScopedTokenService(QaTurnRepository turns, QaSessionRepository sessions,
                                @Value("${devsim.qa.turn-timeout:10m}") Duration turnTimeout) {
        this.turns = turns;
        this.sessions = sessions;
        this.tokenTtl = turnTimeout;
    }

    /** TX-A 内调用：签发并落 hash（同一事务，轮次提交时 token 即生效）。 */
    public String issue(QaTurnEntity turn) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String plaintext = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        turn.issueScopedToken(sha256(plaintext), Instant.now().plus(tokenTtl));
        return plaintext;
    }

    /** 解析并校验；任何不满足（未知/终态/过期）一律 empty（调用方 401）。 */
    public Optional<QaScope> resolve(String plaintext) {
        if (plaintext == null || plaintext.isBlank() || plaintext.length() > 128) {
            return Optional.empty();
        }
        return turns.findByScopedTokenHash(sha256(plaintext))
                .filter(t -> QaTurnEntity.STATUS_RUNNING.equals(t.getStatus()))
                .filter(t -> t.getScopedTokenExpiresAt() == null
                        || t.getScopedTokenExpiresAt().isAfter(Instant.now()))
                .flatMap(t -> sessions.findById(t.getQaSessionId())
                        .map(s -> new QaScope(t.getId(), s.getId(), s.getTaskInstanceId(),
                                t.getTenantId())));
    }

    static String sha256(String plaintext) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(plaintext.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** token 解析出的授权范围：实例身份的唯一来源。tenantId 冗余自轮次行（ADR-003 审计写入用）。 */
    public record QaScope(UUID turnId, UUID qaSessionId, UUID taskInstanceId, UUID tenantId) {
    }
}
