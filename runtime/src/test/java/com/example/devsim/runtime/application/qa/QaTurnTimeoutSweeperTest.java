package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.infrastructure.QaTurnEntity;
import com.example.devsim.runtime.infrastructure.QaTurnRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QaTurnTimeoutSweeper（ADR-002 P5）：超龄无缓冲 → QA_TURN_TIMEOUT + cancel 透传；
 * 活缓冲（runner/恢复在跑）与终态缓冲跳过；缓冲缺失时 append 安全 no-op。
 */
class QaTurnTimeoutSweeperTest {

    private static final Duration TIMEOUT = Duration.ofMinutes(10);
    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private QaTurnRepository turns;
    private QaTurnEventRegistry registry;
    private QaTurnCompleter completer;
    private QaAgentHarness harness;
    private QaTurnTimeoutSweeper sweeper;

    @BeforeEach
    void setUp() {
        turns = mock(QaTurnRepository.class);
        registry = new QaTurnEventRegistry(new ObjectMapper());
        completer = mock(QaTurnCompleter.class);
        harness = mock(QaAgentHarness.class);
        sweeper = new QaTurnTimeoutSweeper(turns, registry, completer, harness, TIMEOUT);
    }

    private QaTurnEntity staleRunning() {
        QaTurnEntity turn = new QaTurnEntity(
                UUID.randomUUID(), TENANT, UUID.randomUUID(), "cmd-1", null, "问题", QaPolicy.VERSION);
        ReflectionTestUtils.setField(turn, "createdAt", Instant.now().minus(TIMEOUT).minusSeconds(60));
        return turn;
    }

    @Test
    void staleRunningWithoutBufferIsTimedOutAndCancelledOnHarness() {
        QaTurnEntity turn = staleRunning(); // 无缓冲：runner 线程已消失（重启漏网/横死）
        when(turns.findByStatusAndCreatedAtBefore(any(), any())).thenReturn(List.of(turn));

        sweeper.sweep();

        verify(completer).failBestEffort(turn.getId(), "QA_TURN_TIMEOUT");
        verify(harness).cancelTurn(turn.getId());
    }

    @Test
    void staleRunningWithLiveBufferIsSkipped() {
        QaTurnEntity turn = staleRunning();
        registry.createTurn(turn.getId()); // 活缓冲：恢复中/runner 在跑，不归清扫器管
        when(turns.findByStatusAndCreatedAtBefore(any(), any())).thenReturn(List.of(turn));

        sweeper.sweep();

        verify(completer, never()).failBestEffort(any(), any());
        verify(harness, never()).cancelTurn(any());
    }

    @Test
    void staleRunningWithTerminalBufferIsSweptSafely() {
        // 缓冲已终态但 DB 行还 RUNNING（终态回写与清扫竞态的败者）：append 返回 null，
        // CAS 幂等，不产生二次事件
        QaTurnEntity turn = staleRunning();
        registry.createTurn(turn.getId());
        registry.append(turn.getId(), "cancelled", java.util.Map.of());
        when(turns.findByStatusAndCreatedAtBefore(any(), any())).thenReturn(List.of(turn));

        sweeper.sweep();

        verify(completer).failBestEffort(turn.getId(), "QA_TURN_TIMEOUT");
        var events = registry.buffer(turn.getId()).events();
        org.assertj.core.api.Assertions.assertThat(events)
                .extracting(QaTurnEventRegistry.TurnEvent::type)
                .containsExactly("cancelled"); // 终态缓冲不被二次写入
    }

    @Test
    void emptyResultIsNoop() {
        when(turns.findByStatusAndCreatedAtBefore(any(), any())).thenReturn(List.of());

        sweeper.sweep();

        verify(completer, never()).failBestEffort(any(), any());
    }
}
