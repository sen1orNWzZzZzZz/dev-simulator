package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.infrastructure.QaSessionEntity;
import com.example.devsim.runtime.infrastructure.QaSessionRepository;
import com.example.devsim.runtime.infrastructure.QaTurnEntity;
import com.example.devsim.runtime.infrastructure.QaTurnRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QaTurnRunner.resume（ADR-002 P5）：RUNNING 轮次重挂 sidecar 流——
 * 全量回放走 TX-B complete（provider/model 取 handle 真实值）；404 →
 * QA_TURN_LOST；轮次已非 RUNNING（并发 cancel）→ 静默退出。
 */
class QaTurnRunnerResumeTest {

    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private TaskInstanceRepository instances;
    private QaSessionRepository sessions;
    private QaTurnRepository turns;
    private QaContextSnapshotBuilder snapshotBuilder;
    private ResumableQaAgentHarness harness;
    private QaTurnEventRegistry registry;
    private QaTurnCompleter completer;
    private QaTurnRunner runner;

    private QaTurnEntity turn;
    private QaSessionEntity session;
    private QaContextSnapshotBuilder.BuiltSnapshot snapshot;

    @BeforeEach
    void setUp() {
        instances = mock(TaskInstanceRepository.class);
        sessions = mock(QaSessionRepository.class);
        turns = mock(QaTurnRepository.class);
        snapshotBuilder = mock(QaContextSnapshotBuilder.class);
        harness = mock(ResumableQaAgentHarness.class);
        registry = new QaTurnEventRegistry(new ObjectMapper());
        completer = mock(QaTurnCompleter.class);
        runner = new QaTurnRunner(instances, sessions, turns, snapshotBuilder, harness,
                registry, completer, new QaOutputGuard());

        UUID instanceId = UUID.randomUUID();
        turn = new QaTurnEntity(UUID.randomUUID(), TENANT, UUID.randomUUID(), "cmd-r", "step-one",
                "问题", QaPolicy.VERSION);
        session = new QaSessionEntity(turn.getQaSessionId(), TENANT, "student-1", instanceId,
                UUID.randomUUID(), "digest-1", UUID.randomUUID(), QaPolicy.VERSION);
        TaskInstanceEntity instance = new TaskInstanceEntity(instanceId, TENANT, "student-1",
                session.getTaskReleaseId(), "RUNNING", null);
        snapshot = new QaContextSnapshotBuilder.BuiltSnapshot("{}", "a".repeat(64), 0, 7, false, 3,
                "step-one", "最近检查摘要", QaHintLevel.DIAGNOSTIC, List.of());

        when(turns.findById(turn.getId())).thenReturn(Optional.of(turn));
        when(sessions.findById(session.getId())).thenReturn(Optional.of(session));
        when(instances.findById(instanceId)).thenReturn(Optional.of(instance));
        when(snapshotBuilder.build(instance, session, "step-one")).thenReturn(snapshot);
        registry.createTurn(turn.getId());
    }

    @Test
    void resumeReplaysToCompletionWithSidecarIdentity() {
        when(harness.resumeTurn(eq(turn.getId()), any())).thenAnswer(inv -> {
            QaEventSink sink = inv.getArgument(1);
            sink.onStarted(); // sidecar 回放自身 started（registry sink 忽略，见 QaTurnEventRegistry）
            sink.onToken("恢复的回答");
            sink.onCompleted(new QaAgentHarness.QaTurnResult("恢复的回答", "STUB", 0, 0));
            return new QaAgentHarness.QaTurnHandle(turn.getId(), "qa-agent-sidecar", "rule-v1");
        });

        runner.resume(turn.getId());

        // TX-B：provider/model 取 handle（恢复轮次审计真实服务方）
        verify(completer).complete(eq(turn.getId()), same(snapshot),
                org.mockito.ArgumentMatchers.argThat(r -> r.assistantMessage().equals("恢复的回答")),
                anyLong(), eq("qa-agent-sidecar"), eq("rule-v1"));
        // 缓冲：runner 的 started（contextInfo）+ 回放 token + completed
        assertThat(registry.buffer(turn.getId()).events())
                .extracting(QaTurnEventRegistry.TurnEvent::type)
                .containsExactly("started", "token", "completed");
    }

    @Test
    void resumeOnForgottenTurnBecomesLost() {
        when(harness.resumeTurn(eq(turn.getId()), any())).thenAnswer(inv -> {
            QaEventSink sink = inv.getArgument(1);
            sink.onFailed("QA_TURN_LOST", "轮次已不可恢复，请重新提问");
            return new QaAgentHarness.QaTurnHandle(turn.getId(), "qa-agent-sidecar", "rule-v1");
        });

        runner.resume(turn.getId());

        verify(completer).failBestEffort(turn.getId(), "QA_TURN_LOST");
        verify(completer, never()).complete(any(), any(), any(), anyLong(), any(), any());
    }

    @Test
    void resumeSkipsTurnAlreadyTerminal() {
        turn.cancel(); // 与 cancel 并发：恢复线程醒来时轮次已终态

        runner.resume(turn.getId());

        verify(harness, never()).resumeTurn(any(), any());
        verify(completer, never()).complete(any(), any(), any(), anyLong(), any(), any());
        verify(completer, never()).failBestEffort(any(), any());
    }
}
