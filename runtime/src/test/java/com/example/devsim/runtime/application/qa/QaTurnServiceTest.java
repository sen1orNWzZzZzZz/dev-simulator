package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.infrastructure.QaSessionEntity;
import com.example.devsim.runtime.infrastructure.QaSessionRepository;
import com.example.devsim.runtime.infrastructure.QaTurnEntity;
import com.example.devsim.runtime.infrastructure.QaTurnRepository;
import com.example.devsim.runtime.infrastructure.StepInstanceEntity;
import com.example.devsim.runtime.infrastructure.StepInstanceRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** QaTurnService 门面 + TX-A/TX-B：幂等重放、活跃冲突 409、孤儿清理、harness 故障降级、越权 404。 */
class QaTurnServiceTest {

    private static final String USER = "student-1";

    private TaskInstanceRepository instances;
    private StepInstanceRepository steps;
    private QaSessionRepository sessions;
    private QaTurnRepository turns;
    private TaskReleaseRepository releases;
    private QaAgentHarness harness;
    private QaTurnService service;

    private UUID instanceId;
    private TaskInstanceEntity instance;
    private QaSessionEntity session;
    private final Map<UUID, QaTurnEntity> turnStore = new HashMap<>();

    @BeforeEach
    void setUp() {
        instances = mock(TaskInstanceRepository.class);
        steps = mock(StepInstanceRepository.class);
        sessions = mock(QaSessionRepository.class);
        turns = mock(QaTurnRepository.class);
        releases = mock(TaskReleaseRepository.class);
        harness = mock(QaAgentHarness.class);

        instanceId = UUID.randomUUID();
        UUID releaseId = UUID.randomUUID();
        instance = new TaskInstanceEntity(instanceId, USER, releaseId, "RUNNING", null);
        session = new QaSessionEntity(UUID.randomUUID(), USER, instanceId, releaseId,
                "digest-1", UUID.randomUUID(), QaPolicy.VERSION);
        StepInstanceEntity stepOne = new StepInstanceEntity(UUID.randomUUID(), instanceId, "step-one", "IN_PROGRESS");

        when(instances.findById(instanceId)).thenReturn(Optional.of(instance));
        when(steps.findByTaskInstanceIdAndStepKey(instanceId, "step-one")).thenReturn(Optional.of(stepOne));
        when(sessions.findByUserIdAndTaskInstanceIdAndAgentPolicyVersion(USER, instanceId, QaPolicy.VERSION))
                .thenReturn(Optional.of(session));
        when(sessions.findById(session.getId())).thenReturn(Optional.of(session));
        when(turns.findByQaSessionIdAndCommandId(eq(session.getId()), any())).thenReturn(Optional.empty());
        when(turns.findByQaSessionIdAndStatus(session.getId(), QaTurnEntity.STATUS_RUNNING))
                .thenReturn(Optional.empty());
        when(turns.saveAndFlush(any())).thenAnswer(inv -> {
            QaTurnEntity turn = inv.getArgument(0);
            turnStore.put(turn.getId(), turn);
            return turn;
        });
        when(turns.findById(any())).thenAnswer(inv -> Optional.ofNullable(turnStore.get(inv.getArgument(0))));
        when(turns.save(any())).thenAnswer(inv -> inv.getArgument(0));

        QaContextSnapshotBuilder snapshotBuilder = mock(QaContextSnapshotBuilder.class);
        when(snapshotBuilder.build(any(), any(), any())).thenReturn(
                new QaContextSnapshotBuilder.BuiltSnapshot("{}", "a".repeat(64), 0, 7, false, 3,
                        "step-one", "最近检查摘要"));
        when(harness.provider()).thenReturn("stub");
        when(harness.model()).thenReturn("stub-v1");
        when(harness.startTurn(any())).thenReturn(
                new QaAgentHarness.QaTurnResult("这是回答", StubQaAgentHarness.FINISH_STUB, 0, 0));

        QaSessionService sessionService = new QaSessionService(sessions, turns, releases);
        QaTurnCommand turnCommand = new QaTurnCommand(instances, steps, turns, sessionService);
        QaTurnCompleter turnCompleter = new QaTurnCompleter(turns, sessions);
        service = new QaTurnService(instances, sessionService, turnCommand, turnCompleter,
                snapshotBuilder, harness);
    }

    @Test
    void happyPathCompletesTurnAndAdvancesSessionCursor() {
        var view = service.ask(instanceId, USER, "cmd-1", "step-one", "怎么弄？");

        assertThat(view.status()).isEqualTo(QaTurnEntity.STATUS_COMPLETED);
        assertThat(view.assistantMessage()).isEqualTo("这是回答");
        assertThat(view.finishReason()).isEqualTo(StubQaAgentHarness.FINISH_STUB);
        assertThat(view.replayed()).isFalse();
        assertThat(view.contextInfo().activityCount()).isEqualTo(3);
        assertThat(view.contextInfo().latestCheckSummary()).isEqualTo("最近检查摘要");
        // TX-B 回写会话消费进度
        assertThat(session.getLastActivityCursor()).isEqualTo(7);
        assertThat(session.getLastTurnAt()).isNotNull();
    }

    @Test
    void sameCommandIdReplaysWithoutNewTurn() {
        QaTurnEntity done = new QaTurnEntity(
                UUID.randomUUID(), session.getId(), "cmd-1", "step-one", "原问题", QaPolicy.VERSION);
        done.complete("原回答", "h", 0L, 7L, "diagnostic", "stub", "stub-v1",
                StubQaAgentHarness.FINISH_STUB, 0, 0, 5);
        when(turns.findByQaSessionIdAndCommandId(session.getId(), "cmd-1")).thenReturn(Optional.of(done));

        var view = service.ask(instanceId, USER, "cmd-1", "step-one", "怎么弄？");

        assertThat(view.replayed()).isTrue();
        assertThat(view.turnId()).isEqualTo(done.getId());
        assertThat(view.assistantMessage()).isEqualTo("原回答");
        assertThat(view.contextInfo()).isNull(); // 重放无上下文摘要，前端按 null 处理
        verify(harness, never()).startTurn(any());
        verify(turns, never()).saveAndFlush(any());
    }

    @Test
    void freshRunningTurnConflicts409() {
        QaTurnEntity active = new QaTurnEntity(
                UUID.randomUUID(), session.getId(), "cmd-other", null, "进行中", QaPolicy.VERSION);
        when(turns.findByQaSessionIdAndStatus(session.getId(), QaTurnEntity.STATUS_RUNNING))
                .thenReturn(Optional.of(active));

        assertThatThrownBy(() -> service.ask(instanceId, USER, "cmd-2", null, "再来"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code()).isEqualTo("QA_TURN_IN_PROGRESS");
    }

    @Test
    void orphanedRunningTurnIsFailedThenProceeds() {
        QaTurnEntity orphan = new QaTurnEntity(
                UUID.randomUUID(), session.getId(), "cmd-old", null, "残留", QaPolicy.VERSION);
        ReflectionTestUtils.setField(orphan, "createdAt",
                Instant.now().minus(QaTurnCommand.ORPHAN_THRESHOLD).minus(Duration.ofMinutes(1)));
        when(turns.findByQaSessionIdAndStatus(session.getId(), QaTurnEntity.STATUS_RUNNING))
                .thenReturn(Optional.of(orphan));

        var view = service.ask(instanceId, USER, "cmd-3", null, "继续");

        assertThat(view.status()).isEqualTo(QaTurnEntity.STATUS_COMPLETED);
        assertThat(orphan.getStatus()).isEqualTo(QaTurnEntity.STATUS_FAILED);
        assertThat(orphan.getErrorCode()).isEqualTo("QA_TURN_ORPHANED");
    }

    @Test
    void harnessFailureMarksTurnFailedAndThrowsUnavailable() {
        when(harness.startTurn(any())).thenThrow(new RuntimeException("boom"));

        assertThatThrownBy(() -> service.ask(instanceId, USER, "cmd-4", null, "会失败"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code()).isEqualTo("QA_UNAVAILABLE");

        assertThat(turnStore.values()).hasSize(1);
        QaTurnEntity turn = turnStore.values().iterator().next();
        assertThat(turn.getStatus()).isEqualTo(QaTurnEntity.STATUS_FAILED);
        assertThat(turn.getErrorCode()).isEqualTo("QA_HARNESS_ERROR");
        // 会话游标不因失败轮次推进
        assertThat(session.getLastActivityCursor()).isNull();
    }

    @Test
    void strangerGets404() {
        assertThatThrownBy(() -> service.ask(instanceId, "someone-else", "cmd-5", null, "偷看"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code()).isEqualTo("TASK_STATE_NOT_FOUND");
        assertThatThrownBy(() -> service.sessionView(instanceId, "someone-else"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code()).isEqualTo("TASK_STATE_NOT_FOUND");
    }

    @Test
    void sessionIsLazilyCreatedOnFirstQuestion() {
        TaskReleaseEntity release = new TaskReleaseEntity(
                instance.getReleaseId(), UUID.randomUUID(), "1.0.0", "simulator.dev/v1alpha1",
                "digest-1", "{}");
        when(releases.findById(instance.getReleaseId())).thenReturn(Optional.of(release));
        when(sessions.findByUserIdAndTaskInstanceIdAndAgentPolicyVersion(USER, instanceId, QaPolicy.VERSION))
                .thenReturn(Optional.empty())   // getOrCreate 首次：miss
                .thenReturn(Optional.of(session)); // insertIgnore 后读回
        when(sessions.insertIgnore(any(), eq(USER), eq(instanceId), any(), eq("digest-1"), any(),
                eq(QaPolicy.VERSION))).thenReturn(1);

        var view = service.ask(instanceId, USER, "cmd-6", null, "首问");

        assertThat(view.status()).isEqualTo(QaTurnEntity.STATUS_COMPLETED);
        verify(sessions).insertIgnore(any(), eq(USER), eq(instanceId), eq(instance.getReleaseId()),
                eq("digest-1"), any(), eq(QaPolicy.VERSION));
    }
}
