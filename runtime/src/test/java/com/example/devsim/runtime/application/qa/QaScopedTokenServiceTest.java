package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.infrastructure.QaSessionEntity;
import com.example.devsim.runtime.infrastructure.QaSessionRepository;
import com.example.devsim.runtime.infrastructure.QaTurnEntity;
import com.example.devsim.runtime.infrastructure.QaTurnRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** QaScopedTokenService：签发/解析往返、终态吊销、过期拒绝、只存 hash。 */
class QaScopedTokenServiceTest {

    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private QaTurnRepository turns;
    private QaScopedTokenService service;
    private QaTurnEntity turn;
    private QaSessionEntity session;

    @BeforeEach
    void setUp() {
        turns = mock(QaTurnRepository.class);
        QaSessionRepository sessions = mock(QaSessionRepository.class);
        service = new QaScopedTokenService(turns, sessions, Duration.ofMinutes(10));
        turn = new QaTurnEntity(UUID.randomUUID(), TENANT, UUID.randomUUID(), "cmd-1", null, "问", QaPolicy.VERSION);
        session = new QaSessionEntity(turn.getQaSessionId(), TENANT, "student-1", UUID.randomUUID(),
                UUID.randomUUID(), "digest-1", UUID.randomUUID(), QaPolicy.VERSION);
        when(turns.findByScopedTokenHash(anyString())).thenAnswer(inv ->
                inv.getArgument(0).equals(turn.getScopedTokenHash())
                        ? Optional.of(turn) : Optional.empty());
        when(sessions.findById(turn.getQaSessionId())).thenReturn(Optional.of(session));
    }

    @Test
    void issueResolveRoundtrip() {
        String plaintext = service.issue(turn);

        assertThat(plaintext).isNotBlank();
        // 只存 sha256：明文本身不落库，hash 是 64 位 hex
        assertThat(turn.getScopedTokenHash()).hasSize(64).isNotEqualTo(plaintext);
        assertThat(turn.getScopedTokenExpiresAt()).isAfter(Instant.now());

        var scope = service.resolve(plaintext);
        assertThat(scope).isPresent();
        assertThat(scope.get().turnId()).isEqualTo(turn.getId());
        assertThat(scope.get().qaSessionId()).isEqualTo(turn.getQaSessionId());
        assertThat(scope.get().taskInstanceId()).isEqualTo(session.getTaskInstanceId());
    }

    @Test
    void terminalTurnRevokesTokenImplicitly() {
        String plaintext = service.issue(turn);
        turn.fail("QA_HARNESS_ERROR"); // 终态 = 隐式吊销，无需显式回收

        assertThat(service.resolve(plaintext)).isEmpty();
    }

    @Test
    void expiredTokenRejected() {
        String plaintext = service.issue(turn);
        ReflectionTestUtils.setField(turn, "scopedTokenExpiresAt", Instant.now().minusSeconds(1));

        assertThat(service.resolve(plaintext)).isEmpty();
    }

    @Test
    void unknownOrMalformedTokenRejected() {
        assertThat(service.resolve("not-a-real-token")).isEmpty();
        assertThat(service.resolve(null)).isEmpty();
        assertThat(service.resolve("")).isEmpty();
        assertThat(service.resolve("x".repeat(200))).isEmpty(); // 超长直接拒
    }

    @Test
    void sha256IsStableHex() {
        assertThat(QaScopedTokenService.sha256("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
