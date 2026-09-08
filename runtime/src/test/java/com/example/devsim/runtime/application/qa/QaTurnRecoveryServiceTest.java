package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.infrastructure.QaTurnEntity;
import com.example.devsim.runtime.infrastructure.QaTurnRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QaTurnRecoveryService（ADR-002 P5）：启动扫描 RUNNING 轮次——
 * 先同步建缓冲；stub（非 Resumable）全 LOST；sidecar 不可达全 LOST；
 * 可达则逐条提交 resume；执行器拒收落 LOST。
 */
class QaTurnRecoveryServiceTest {

    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private QaTurnRepository turns;
    private QaTurnEventRegistry registry;
    private QaTurnCompleter completer;
    private QaTurnRunner runner;

    private static ThreadPoolTaskExecutor sameThreadExecutor() {
        return new ThreadPoolTaskExecutor() {
            @Override
            public void execute(Runnable task) {
                task.run();
            }
        };
    }

    @BeforeEach
    void setUp() {
        turns = mock(QaTurnRepository.class);
        registry = new QaTurnEventRegistry(new ObjectMapper());
        completer = mock(QaTurnCompleter.class);
        runner = mock(QaTurnRunner.class);
    }

    private QaTurnEntity runningTurn() {
        return new QaTurnEntity(UUID.randomUUID(), TENANT, UUID.randomUUID(), "cmd-1", null,
                "问题", QaPolicy.VERSION);
    }

    private void invoke(QaAgentHarness harness) {
        new QaTurnRecoveryService(turns, registry, completer, runner, harness, sameThreadExecutor())
                .run(new DefaultApplicationArguments());
    }

    @Test
    void noRunningTurnsIsNoop() {
        QaAgentHarness harness = mock(QaAgentHarness.class);
        when(turns.findByStatus(QaTurnEntity.STATUS_RUNNING)).thenReturn(List.of());

        invoke(harness);

        verify(harness, never()).health(); // 无残留时连健康探测都不做
        verify(completer, never()).failBestEffort(any(), any());
    }

    @Test
    void stubHarnessMarksAllLost() {
        QaTurnEntity turn = runningTurn();
        when(turns.findByStatus(QaTurnEntity.STATUS_RUNNING)).thenReturn(List.of(turn));
        QaAgentHarness stub = mock(QaAgentHarness.class); // 非 Resumable

        invoke(stub);

        verify(completer).failBestEffort(turn.getId(), "QA_TURN_LOST");
        assertThat(registry.buffer(turn.getId()).events())
                .extracting(QaTurnEventRegistry.TurnEvent::type)
                .containsExactly("failed");
        assertThat(registry.buffer(turn.getId()).events().get(0).payloadJson())
                .contains("QA_TURN_LOST");
        verify(runner, never()).resume(any());
    }

    @Test
    void unreachableSidecarMarksAllLost() {
        QaTurnEntity turn = runningTurn();
        when(turns.findByStatus(QaTurnEntity.STATUS_RUNNING)).thenReturn(List.of(turn));
        ResumableQaAgentHarness harness = mock(ResumableQaAgentHarness.class);
        when(harness.health()).thenReturn(new QaAgentHarness.HarnessHealth(false, "down"));

        invoke(harness);

        verify(completer).failBestEffort(turn.getId(), "QA_TURN_LOST");
        verify(runner, never()).resume(any());
    }

    @Test
    void reachableSidecarResumesEachTurn() {
        QaTurnEntity t1 = runningTurn();
        QaTurnEntity t2 = runningTurn();
        when(turns.findByStatus(QaTurnEntity.STATUS_RUNNING)).thenReturn(List.of(t1, t2));
        ResumableQaAgentHarness harness = mock(ResumableQaAgentHarness.class);
        when(harness.health()).thenReturn(new QaAgentHarness.HarnessHealth(true, "ok"));

        invoke(harness);

        // 缓冲先于 resume 建好（attach 的 LOST 误判窗口闭合）
        assertThat(registry.buffer(t1.getId())).isNotNull();
        assertThat(registry.buffer(t2.getId())).isNotNull();
        verify(runner).resume(t1.getId());
        verify(runner).resume(t2.getId());
        verify(completer, never()).failBestEffort(any(), any());
    }

    @Test
    void executorRejectionFallsBackToLost() {
        QaTurnEntity turn = runningTurn();
        when(turns.findByStatus(QaTurnEntity.STATUS_RUNNING)).thenReturn(List.of(turn));
        ResumableQaAgentHarness harness = mock(ResumableQaAgentHarness.class);
        when(harness.health()).thenReturn(new QaAgentHarness.HarnessHealth(true, "ok"));
        ThreadPoolTaskExecutor rejecting = new ThreadPoolTaskExecutor() {
            @Override
            public void execute(Runnable task) {
                throw new RejectedExecutionException("queue full");
            }
        };

        new QaTurnRecoveryService(turns, registry, completer, runner, harness, rejecting)
                .run(new DefaultApplicationArguments());

        verify(completer).failBestEffort(turn.getId(), "QA_TURN_LOST");
    }
}
