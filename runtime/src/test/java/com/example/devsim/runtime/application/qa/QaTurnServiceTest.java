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
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QaTurnService 异步门面 + TX-A/TX-B（ADR-002 P3）：202 受理、终态事件驱动
 * TX-B、幂等重放（终态 200 / RUNNING 202 重挂）、活跃冲突 409、孤儿清理、
 * harness 故障 → 失败事件 + FAILED（不再抛 503）、执行器拒收 → QA_BUSY、
 * 取消、缓冲丢失 → QA_TURN_LOST、越权 404。
 * same-thread executor 注入保持时序断言（runner 在 ask 返回前同步跑完）。
 */
class QaTurnServiceTest {

    private static final String USER = "student-1";
    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private TaskInstanceRepository instances;
    private StepInstanceRepository steps;
    private QaSessionRepository sessions;
    private QaTurnRepository turns;
    private TaskReleaseRepository releases;
    private QaAgentHarness harness;
    private QaTurnEventRegistry registry;
    private QaContextSnapshotBuilder snapshotBuilder;

    private void stubSnapshot(List<String> withheldHintContents) {
        when(snapshotBuilder.build(any(), any(), any())).thenReturn(
                new QaContextSnapshotBuilder.BuiltSnapshot("{}", "a".repeat(64), 0, 7, false, 3,
                        "step-one", "最近检查摘要", QaHintLevel.DIAGNOSTIC, withheldHintContents));
    }
    private QaTurnService service;

    private UUID instanceId;
    private TaskInstanceEntity instance;
    private QaSessionEntity session;
    private final Map<UUID, QaTurnEntity> turnStore = new HashMap<>();

    /** 同步执行器：runner 在调用线程内跑完，断言时序与 P2 同步版一致。 */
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
        instances = mock(TaskInstanceRepository.class);
        steps = mock(StepInstanceRepository.class);
        sessions = mock(QaSessionRepository.class);
        turns = mock(QaTurnRepository.class);
        releases = mock(TaskReleaseRepository.class);
        harness = mock(QaAgentHarness.class);

        instanceId = UUID.randomUUID();
        UUID releaseId = UUID.randomUUID();
        instance = new TaskInstanceEntity(instanceId, TENANT, USER, releaseId, "RUNNING", null);
        session = new QaSessionEntity(UUID.randomUUID(), TENANT, USER, instanceId, releaseId,
                "digest-1", UUID.randomUUID(), QaPolicy.VERSION);
        StepInstanceEntity stepOne = new StepInstanceEntity(UUID.randomUUID(), TENANT, instanceId, "step-one", "IN_PROGRESS");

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
        // 终态 CAS 的内存仿真：仅 RUNNING 可迁移，返回受影响行数
        when(turns.markTerminalIfRunning(any(), any(), any(), any())).thenAnswer(inv -> {
            QaTurnEntity turn = turnStore.get(inv.getArgument(0));
            if (turn == null || !QaTurnEntity.STATUS_RUNNING.equals(turn.getStatus())) {
                return 0;
            }
            if (QaTurnEntity.STATUS_CANCELLED.equals(inv.getArgument(1))) {
                turn.cancel();
            } else {
                turn.fail(inv.getArgument(2));
            }
            return 1;
        });
        when(turns.markGuardBlockedIfRunning(any(), any(), any(), any())).thenAnswer(inv -> {
            QaTurnEntity turn = turnStore.get(inv.getArgument(0));
            if (turn == null || !QaTurnEntity.STATUS_RUNNING.equals(turn.getStatus())) {
                return 0;
            }
            turn.failWithGuard(inv.getArgument(1), inv.getArgument(2));
            return 1;
        });

        snapshotBuilder = mock(QaContextSnapshotBuilder.class);
        stubSnapshot(List.of());
        when(harness.provider()).thenReturn("stub");
        when(harness.model()).thenReturn("stub-v1");
        when(harness.health()).thenReturn(new QaAgentHarness.HarnessHealth(true, "ok"));
        when(harness.startTurn(any(), any())).thenAnswer(inv -> {
            QaEventSink sink = inv.getArgument(1);
            sink.onStarted();
            sink.onToken("这是回答");
            sink.onCompleted(new QaAgentHarness.QaTurnResult(
                    "这是回答", StubQaAgentHarness.FINISH_STUB, 0, 0));
            return new QaAgentHarness.QaTurnHandle(
                    inv.getArgument(0, QaAgentHarness.QaTurnRequest.class).turnId(), "stub", "stub-v1");
        });

        QaSessionService sessionService = new QaSessionService(sessions, turns, releases);
        QaTurnCommand turnCommand = new QaTurnCommand(instances, steps, turns, sessionService,
                new QaScopedTokenService(turns, sessions, Duration.ofMinutes(10)));
        QaTurnCompleter turnCompleter = new QaTurnCompleter(turns, sessions);
        registry = spy(new QaTurnEventRegistry(new ObjectMapper()));
        QaTurnRunner runner = new QaTurnRunner(instances, sessions, turns, snapshotBuilder, harness,
                registry, turnCompleter, new QaOutputGuard());
        service = new QaTurnService(instances, turns, sessionService, turnCommand, turnCompleter,
                runner, registry, harness, sameThreadExecutor(), new QaRateLimiter(false, 10, 5));
    }

    @Test
    void happyPathAccepted202ThenCompletesViaTerminalEvent() {
        var outcome = service.ask(instanceId, USER, "cmd-1", "step-one", "怎么弄？");

        // 202 受理形态
        assertThat(outcome.isReplay()).isFalse();
        assertThat(outcome.accepted().qaSessionId()).isEqualTo(session.getId());
        assertThat(outcome.accepted().streamUrl())
                .isEqualTo("/api/task-instances/" + instanceId + "/qa/turns/"
                        + outcome.accepted().turnId() + "/events");
        // scoped token 已签发（TX-A 内）
        QaTurnEntity turn = turnStore.get(outcome.accepted().turnId());
        assertThat(turn.getScopedTokenHash()).isNotNull().hasSize(64);
        // 终态事件 → TX-B 落 COMPLETED
        assertThat(turn.getStatus()).isEqualTo(QaTurnEntity.STATUS_COMPLETED);
        assertThat(turn.getAssistantMessage()).isEqualTo("这是回答");
        assertThat(turn.getFinishReason()).isEqualTo(StubQaAgentHarness.FINISH_STUB);
        assertThat(turn.getModelProvider()).isEqualTo("stub");
        // 会话消费游标推进
        assertThat(session.getLastActivityCursor()).isEqualTo(7);
        assertThat(session.getLastTurnAt()).isNotNull();
        // 事件缓冲：started（含 contextInfo）→ token → completed
        var events = registry.buffer(turn.getId()).events();
        assertThat(events).extracting(QaTurnEventRegistry.TurnEvent::type)
                .containsExactly("started", "token", "completed");
        assertThat(events.get(0).payloadJson()).contains("最近检查摘要").contains("\"activityCount\":3");
    }

    @Test
    void terminalSameCommandIdReplays200WithoutNewTurn() {
        QaTurnEntity done = new QaTurnEntity(
                UUID.randomUUID(), TENANT, session.getId(), "cmd-1", "step-one", "原问题", QaPolicy.VERSION);
        done.complete("原回答", "h", 0L, 7L, "diagnostic", "stub", "stub-v1",
                StubQaAgentHarness.FINISH_STUB, 0, 0, 5);
        when(turns.findByQaSessionIdAndCommandId(session.getId(), "cmd-1")).thenReturn(Optional.of(done));

        var outcome = service.ask(instanceId, USER, "cmd-1", "step-one", "怎么弄？");

        assertThat(outcome.isReplay()).isTrue();
        assertThat(outcome.replayedView().turnId()).isEqualTo(done.getId());
        assertThat(outcome.replayedView().assistantMessage()).isEqualTo("原回答");
        assertThat(outcome.replayedView().contextInfo()).isNull(); // 重放无上下文摘要
        verify(harness, never()).startTurn(any(), any());
        verify(turns, never()).saveAndFlush(any());
    }

    @Test
    void runningSameCommandIdReattaches202WithSameStreamUrl() {
        QaTurnEntity running = new QaTurnEntity(
                UUID.randomUUID(), TENANT, session.getId(), "cmd-1", "step-one", "进行中问题", QaPolicy.VERSION);
        when(turns.findByQaSessionIdAndCommandId(session.getId(), "cmd-1")).thenReturn(Optional.of(running));

        var outcome = service.ask(instanceId, USER, "cmd-1", "step-one", "怎么弄？");

        assertThat(outcome.isReplay()).isFalse();
        assertThat(outcome.accepted().turnId()).isEqualTo(running.getId());
        assertThat(outcome.accepted().streamUrl()).contains(running.getId().toString());
        // 不产生新轮次、不重复调 harness
        verify(harness, never()).startTurn(any(), any());
        verify(turns, never()).saveAndFlush(any());
    }

    @Test
    void freshRunningTurnConflicts409() {
        QaTurnEntity active = new QaTurnEntity(
                UUID.randomUUID(), TENANT, session.getId(), "cmd-other", null, "进行中", QaPolicy.VERSION);
        when(turns.findByQaSessionIdAndStatus(session.getId(), QaTurnEntity.STATUS_RUNNING))
                .thenReturn(Optional.of(active));

        assertThatThrownBy(() -> service.ask(instanceId, USER, "cmd-2", null, "再来"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code()).isEqualTo("QA_TURN_IN_PROGRESS");
    }

    @Test
    void orphanedRunningTurnIsFailedThenProceeds() {
        QaTurnEntity orphan = new QaTurnEntity(
                UUID.randomUUID(), TENANT, session.getId(), "cmd-old", null, "残留", QaPolicy.VERSION);
        ReflectionTestUtils.setField(orphan, "createdAt",
                Instant.now().minus(QaTurnCommand.ORPHAN_THRESHOLD).minus(Duration.ofMinutes(1)));
        turnStore.put(orphan.getId(), orphan); // P5 起孤儿清理走 CAS（内存仿真按 id 查 turnStore）
        when(turns.findByQaSessionIdAndStatus(session.getId(), QaTurnEntity.STATUS_RUNNING))
                .thenReturn(Optional.of(orphan));

        var outcome = service.ask(instanceId, USER, "cmd-3", null, "继续");

        assertThat(outcome.isReplay()).isFalse();
        assertThat(turnStore.get(outcome.accepted().turnId()).getStatus())
                .isEqualTo(QaTurnEntity.STATUS_COMPLETED);
        assertThat(orphan.getStatus()).isEqualTo(QaTurnEntity.STATUS_FAILED);
        assertThat(orphan.getErrorCode()).isEqualTo("QA_TURN_ORPHANED");
    }

    @Test
    void harnessFailureBecomesFailedEventAndFailedTurn() {
        // doThrow：when(...) 会先真实触发 setUp 的 thenAnswer（参数为 null 导致 NPE）
        org.mockito.Mockito.doThrow(new RuntimeException("boom"))
                .when(harness).startTurn(any(), any());

        // P3 异步语义：ask 正常 202，失败体现在事件流 + TX-B FAILED（不再同步抛 QA_UNAVAILABLE）
        var outcome = service.ask(instanceId, USER, "cmd-4", null, "会失败");

        assertThat(outcome.isReplay()).isFalse();
        QaTurnEntity turn = turnStore.get(outcome.accepted().turnId());
        assertThat(turn.getStatus()).isEqualTo(QaTurnEntity.STATUS_FAILED);
        assertThat(turn.getErrorCode()).isEqualTo("QA_HARNESS_ERROR");
        var events = registry.buffer(turn.getId()).events();
        assertThat(events).extracting(QaTurnEventRegistry.TurnEvent::type)
                .containsExactly("started", "failed");
        // 会话游标不因失败轮次推进
        assertThat(session.getLastActivityCursor()).isNull();
    }

    @Test
    void guardHitBlocksLeakingAnswerWithPolicyBlock() {
        // P4 输出 guard：harness 产出含未暴露 hint 内容 → 轮次 FAILED(QA_POLICY_BLOCK)
        // + guard_rule 留痕 + 事件流只有 failed(policyBlock)，泄漏的 completed 不发出
        stubSnapshot(List.of("绝密解法内容"));
        org.mockito.Mockito.doAnswer(inv -> {
            QaEventSink sink = inv.getArgument(1);
            sink.onStarted();
            sink.onToken("好，");
            sink.onCompleted(new QaAgentHarness.QaTurnResult(
                    "好，绝密解法内容 拿去", StubQaAgentHarness.FINISH_STUB, 0, 0));
            return new QaAgentHarness.QaTurnHandle(
                    inv.getArgument(0, QaAgentHarness.QaTurnRequest.class).turnId(), "stub", "stub-v1");
        }).when(harness).startTurn(any(), any());

        var outcome = service.ask(instanceId, USER, "cmd-guard", null, "正常问题");

        assertThat(outcome.isReplay()).isFalse();
        QaTurnEntity turn = turnStore.get(outcome.accepted().turnId());
        assertThat(turn.getStatus()).isEqualTo(QaTurnEntity.STATUS_FAILED);
        assertThat(turn.getErrorCode()).isEqualTo(QaOutputGuard.ERROR_POLICY_BLOCK);
        assertThat(turn.getGuardRule()).isEqualTo(QaOutputGuard.RULE_HINT_LEAK);
        assertThat(turn.getAssistantMessage()).isNull(); // 泄漏内容不落库
        var events = registry.buffer(turn.getId()).events();
        assertThat(events).extracting(QaTurnEventRegistry.TurnEvent::type)
                .containsExactly("started", "token", "failed");
        assertThat(events.get(2).payloadJson()).contains("\"policyBlock\":true")
                .contains("QA_POLICY_BLOCK")
                .doesNotContain("绝密解法内容");
    }

    @Test
    void executorRejectionFailsTurnAndThrowsBusy() {
        ThreadPoolTaskExecutor rejecting = new ThreadPoolTaskExecutor() {
            @Override
            public void execute(Runnable task) {
                throw new RejectedExecutionException("queue full");
            }
        };
        QaSessionService sessionService = new QaSessionService(sessions, turns, releases);
        QaTurnCommand turnCommand = new QaTurnCommand(instances, steps, turns, sessionService,
                new QaScopedTokenService(turns, sessions, Duration.ofMinutes(10)));
        QaTurnCompleter turnCompleter = new QaTurnCompleter(turns, sessions);
        QaContextSnapshotBuilder snapshotBuilder = mock(QaContextSnapshotBuilder.class);
        QaTurnService busy = new QaTurnService(instances, turns, sessionService, turnCommand, turnCompleter,
                new QaTurnRunner(instances, sessions, turns, snapshotBuilder, harness, registry,
                        turnCompleter, new QaOutputGuard()),
                registry, harness, rejecting, new QaRateLimiter(false, 10, 5));

        assertThatThrownBy(() -> busy.ask(instanceId, USER, "cmd-busy", null, "挤不进去"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code()).isEqualTo("QA_BUSY");

        // TX-A 已提交的 RUNNING 行必须落终态
        assertThat(turnStore.values()).hasSize(1);
        QaTurnEntity turn = turnStore.values().iterator().next();
        assertThat(turn.getStatus()).isEqualTo(QaTurnEntity.STATUS_FAILED);
        assertThat(turn.getErrorCode()).isEqualTo("QA_BUSY");
    }

    @Test
    void cancelRunningTurnMarksCancelledAndNotifiesHarness() {
        QaTurnEntity running = new QaTurnEntity(
                UUID.randomUUID(), TENANT, session.getId(), "cmd-c", null, "会被取消", QaPolicy.VERSION);
        turnStore.put(running.getId(), running);

        var result = service.cancelTurn(instanceId, running.getId(), USER);

        assertThat(result.get("status")).isEqualTo(QaTurnEntity.STATUS_CANCELLED);
        assertThat(running.getStatus()).isEqualTo(QaTurnEntity.STATUS_CANCELLED);
        verify(harness).cancelTurn(running.getId());
        // 终态必须先于断流落地：顺序反转会把 runner 唤醒窗口暴露成竞态
        // （P4 回归实测：runner 抢先把轮次置 FAILED，cancel 返回 FAILED）
        var order = inOrder(registry, harness);
        order.verify(registry).append(eq(running.getId()), eq("cancelled"), anyMap());
        order.verify(harness).cancelTurn(running.getId());
    }

    @Test
    void cancelTerminalTurnReturnsCurrentStatusWithoutHarnessCall() {
        QaTurnEntity done = new QaTurnEntity(
                UUID.randomUUID(), TENANT, session.getId(), "cmd-d", null, "已完成", QaPolicy.VERSION);
        done.complete("答", "h", 0L, 1L, "diagnostic", "stub", "stub-v1",
                StubQaAgentHarness.FINISH_STUB, 0, 0, 5);
        turnStore.put(done.getId(), done);

        var result = service.cancelTurn(instanceId, done.getId(), USER);

        assertThat(result.get("status")).isEqualTo(QaTurnEntity.STATUS_COMPLETED);
        verify(harness, never()).cancelTurn(any());
    }

    @Test
    void attachToRunningTurnWithoutBufferMarksTurnLost() {
        // 运行时重启后：RUNNING 行在，事件缓冲已消失 → QA_TURN_LOST
        QaTurnEntity running = new QaTurnEntity(
                UUID.randomUUID(), TENANT, session.getId(), "cmd-lost", null, "丢失的轮次", QaPolicy.VERSION);
        turnStore.put(running.getId(), running);

        service.attachEvents(instanceId, running.getId(), USER, 0);

        assertThat(running.getStatus()).isEqualTo(QaTurnEntity.STATUS_FAILED);
        assertThat(running.getErrorCode()).isEqualTo("QA_TURN_LOST");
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
    void sessionViewCarriesAvailableFlagFromHarnessHealth() {
        var view = service.sessionView(instanceId, USER);
        assertThat(view.available()).isTrue();

        when(harness.health()).thenReturn(new QaAgentHarness.HarnessHealth(false, "down"));
        assertThat(service.sessionView(instanceId, USER).available()).isFalse();
    }

    @Test
    void sessionIsLazilyCreatedOnFirstQuestion() {
        TaskReleaseEntity release = new TaskReleaseEntity(
                instance.getReleaseId(), TENANT, UUID.randomUUID(), "1.0.0", "simulator.dev/v1alpha1",
                "digest-1", "{}");
        when(releases.findById(instance.getReleaseId())).thenReturn(Optional.of(release));
        when(sessions.findByUserIdAndTaskInstanceIdAndAgentPolicyVersion(USER, instanceId, QaPolicy.VERSION))
                .thenReturn(Optional.empty())   // getOrCreate 首次：miss
                .thenReturn(Optional.of(session)); // insertIgnore 后读回
        when(sessions.insertIgnore(any(), any(), eq(USER), eq(instanceId), any(), eq("digest-1"), any(),
                eq(QaPolicy.VERSION))).thenReturn(1);

        var outcome = service.ask(instanceId, USER, "cmd-6", null, "首问");

        assertThat(outcome.isReplay()).isFalse();
        verify(sessions).insertIgnore(any(), eq(TENANT), eq(USER), eq(instanceId), eq(instance.getReleaseId()),
                eq("digest-1"), any(), eq(QaPolicy.VERSION));
    }
}
