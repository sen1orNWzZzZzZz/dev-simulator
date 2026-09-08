package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.infrastructure.CheckExecutionEntity;
import com.example.devsim.runtime.infrastructure.CheckExecutionRepository;
import com.example.devsim.runtime.infrastructure.QaSessionEntity;
import com.example.devsim.runtime.infrastructure.QaSessionRepository;
import com.example.devsim.runtime.infrastructure.QaTurnEntity;
import com.example.devsim.runtime.infrastructure.QaTurnRepository;
import com.example.devsim.runtime.infrastructure.StepInstanceEntity;
import com.example.devsim.runtime.infrastructure.StepInstanceRepository;
import com.example.devsim.runtime.infrastructure.TaskActivityEventEntity;
import com.example.devsim.runtime.infrastructure.TaskActivityEventRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.task.application.TaskCatalogService;
import com.example.devsim.task.application.TaskYamlLoader;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Limit;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * ADR-002 P2 退出标准（RFC §20）：两任务 session 隔离。
 * 同一用户、两个不同任务的实例，走完整服务链（真实 builder + stub harness，
 * 内存 mock 仓储），断言：session/harnessSessionId 互异、上下文快照只含各自
 * 实例数据、活动窗口与消费游标互不串。
 */
class QaSessionIsolationTest {

    private static final String USER = "student-1";
    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private static String yaml(String id, String title, String stepId, String stepTitle) {
        return """
                apiVersion: simulator.dev/v1alpha1
                kind: Task
                metadata: { id: %s, version: 1.0.0, title: %s }
                learning:
                  objectives: [隔离验证]
                environment:
                  sandbox: { image: simulator/java-dev:21 }
                steps:
                  - id: %s
                    title: %s
                    objective: 目标-%s
                    instructions: noop
                    completion:
                      all:
                        - check: { id: c1, type: command.exists, params: { command: bash } }
                completion:
                  requiredSteps: [%s]
                """.formatted(id, title, stepId, stepTitle, stepId, stepId);
    }

    /** 记录每次 startTurn 收到的快照，委托给真实 stub 生成回答。 */
    private static final class RecordingHarness implements QaAgentHarness {
        private final StubQaAgentHarness delegate;
        private final List<QaTurnRequest> requests = new ArrayList<>();

        RecordingHarness(ObjectMapper mapper) {
            this.delegate = new StubQaAgentHarness(mapper);
        }

        @Override
        public QaTurnHandle startTurn(QaTurnRequest request, QaEventSink sink) {
            requests.add(request);
            return delegate.startTurn(request, sink);
        }

        @Override
        public void cancelTurn(UUID turnId) {
            delegate.cancelTurn(turnId);
        }

        @Override
        public void closeSession(UUID harnessSessionId) {
            delegate.closeSession(harnessSessionId);
        }

        @Override
        public HarnessHealth health() {
            return delegate.health();
        }

        @Override
        public String provider() {
            return delegate.provider();
        }

        @Override
        public String model() {
            return delegate.model();
        }
    }

    private final ObjectMapper mapper = new ObjectMapper();

    private UUID instanceA;
    private UUID instanceB;
    private QaTurnService service;
    private RecordingHarness harness;
    private Map<String, QaSessionEntity> sessionStore;
    private Map<UUID, QaTurnEntity> turnsById;

    @BeforeEach
    void setUp() throws Exception {
        TaskInstanceRepository instances = mock(TaskInstanceRepository.class);
        StepInstanceRepository steps = mock(StepInstanceRepository.class);
        CheckExecutionRepository checkExecutions = mock(CheckExecutionRepository.class);
        TaskActivityEventRepository activityEvents = mock(TaskActivityEventRepository.class);
        QaSessionRepository sessions = mock(QaSessionRepository.class);
        QaTurnRepository turns = mock(QaTurnRepository.class);
        TaskReleaseRepository releases = mock(TaskReleaseRepository.class);

        // ---- 两个不同任务的两个实例 ----
        TaskYamlLoader loader = new TaskYamlLoader();
        UUID releaseAId = UUID.randomUUID();
        UUID releaseBId = UUID.randomUUID();
        TaskReleaseEntity releaseA = new TaskReleaseEntity(releaseAId, TENANT, UUID.randomUUID(), "1.0.0",
                "simulator.dev/v1alpha1", "digest-a",
                mapper.writeValueAsString(loader.readTree(yaml("task-a", "Task A", "a-step", "步骤A"))));
        TaskReleaseEntity releaseB = new TaskReleaseEntity(releaseBId, TENANT, UUID.randomUUID(), "1.0.0",
                "simulator.dev/v1alpha1", "digest-b",
                mapper.writeValueAsString(loader.readTree(yaml("task-b", "Task B", "b-step", "步骤B"))));
        instanceA = UUID.randomUUID();
        instanceB = UUID.randomUUID();
        TaskInstanceEntity instA = new TaskInstanceEntity(instanceA, TENANT, USER, releaseAId, "RUNNING", null);
        TaskInstanceEntity instB = new TaskInstanceEntity(instanceB, TENANT, USER, releaseBId, "RUNNING", null);
        StepInstanceEntity stepA = new StepInstanceEntity(UUID.randomUUID(), TENANT, instanceA, "a-step", "IN_PROGRESS");
        StepInstanceEntity stepB = new StepInstanceEntity(UUID.randomUUID(), TENANT, instanceB, "b-step", "AVAILABLE");

        when(instances.findById(instanceA)).thenReturn(Optional.of(instA));
        when(instances.findById(instanceB)).thenReturn(Optional.of(instB));
        when(releases.findById(releaseAId)).thenReturn(Optional.of(releaseA));
        when(releases.findById(releaseBId)).thenReturn(Optional.of(releaseB));
        when(steps.findByTaskInstanceId(instanceA)).thenReturn(List.of(stepA));
        when(steps.findByTaskInstanceId(instanceB)).thenReturn(List.of(stepB));
        when(steps.findByTaskInstanceIdAndStepKey(instanceA, "a-step")).thenReturn(Optional.of(stepA));

        CheckExecutionEntity failedA = new CheckExecutionEntity(UUID.randomUUID(), TENANT, UUID.randomUUID(),
                instanceA, stepA.getId(), "c1", "MANUAL", "FAILED", "cmd-a0");
        failedA.finish("FAILED", "A 的 bash 未找到", null, null, null, 10);
        when(checkExecutions.findByTaskInstanceIdOrderByStartedAtDesc(instanceA))
                .thenReturn(List.of(failedA));
        when(checkExecutions.findByTaskInstanceIdOrderByStartedAtDesc(instanceB))
                .thenReturn(List.of());

        // 活动事件：A 两条（cursor 11/12），B 一条（cursor 5）
        Map<UUID, List<TaskActivityEventEntity>> eventsByInstance = new HashMap<>();
        eventsByInstance.put(instanceA, List.of(
                activityEvent(instanceA, 11L, "{\"command\":\"apt update\"}"),
                activityEvent(instanceA, 12L, "{\"command\":\"apt install redis\"}")));
        eventsByInstance.put(instanceB, List.of(
                activityEvent(instanceB, 5L, "{\"command\":\"ls\"}")));
        when(activityEvents.findByTaskInstanceIdAndCursorGreaterThanOrderByCursorAsc(
                any(), org.mockito.ArgumentMatchers.anyLong(), any(Limit.class)))
                .thenAnswer(inv -> {
                    UUID id = inv.getArgument(0);
                    long after = inv.getArgument(1);
                    Limit limit = inv.getArgument(2);
                    return eventsByInstance.getOrDefault(id, List.of()).stream()
                            .filter(e -> e.getCursor() > after)
                            .limit(limit.max())
                            .toList();
                });

        // ---- qa_session / qa_turn 内存存储 ----
        sessionStore = new HashMap<>();
        Map<UUID, QaSessionEntity> sessionsById = new HashMap<>();
        turnsById = new HashMap<>();
        when(sessions.findByUserIdAndTaskInstanceIdAndAgentPolicyVersion(any(), any(), any()))
                .thenAnswer(inv -> Optional.ofNullable(sessionStore.get(
                        key(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)))));
        when(sessions.insertIgnore(any(), any(), any(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            QaSessionEntity created = new QaSessionEntity(inv.getArgument(0), inv.getArgument(1),
                    inv.getArgument(2), inv.getArgument(3), inv.getArgument(4),
                    inv.getArgument(5), inv.getArgument(6), inv.getArgument(7));
            String key = key(created.getUserId(), created.getTaskInstanceId(),
                    created.getAgentPolicyVersion());
            if (sessionStore.putIfAbsent(key, created) == null) {
                sessionsById.put(created.getId(), created);
                return 1;
            }
            return 0;
        });
        when(sessions.findById(any())).thenAnswer(inv -> Optional.ofNullable(sessionsById.get(inv.getArgument(0))));
        when(sessions.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(turns.findByQaSessionIdAndCommandId(any(), any())).thenAnswer(inv ->
                turnsById.values().stream()
                        .filter(t -> t.getQaSessionId().equals((UUID) inv.getArgument(0))
                                && t.getCommandId().equals(inv.getArgument(1)))
                        .findFirst());
        when(turns.findByQaSessionIdAndStatus(any(), any())).thenAnswer(inv ->
                turnsById.values().stream()
                        .filter(t -> t.getQaSessionId().equals((UUID) inv.getArgument(0))
                                && t.getStatus().equals(inv.getArgument(1)))
                        .findFirst());
        when(turns.saveAndFlush(any())).thenAnswer(inv -> {
            QaTurnEntity turn = inv.getArgument(0);
            turnsById.put(turn.getId(), turn);
            return turn;
        });
        when(turns.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(turns.findById(any())).thenAnswer(inv -> Optional.ofNullable(turnsById.get(inv.getArgument(0))));

        harness = new RecordingHarness(mapper);
        var tenantService = mock(com.example.devsim.tenant.application.TenantService.class);
        when(tenantService.platformTenantId()).thenReturn(TENANT);
        QaContextSnapshotBuilder builder = new QaContextSnapshotBuilder(
                new QaContextReadService(steps, checkExecutions, activityEvents,
                        new QaPolicyService("", false), mapper),
                releases, new TaskCatalogService(releases, loader, tenantService), mapper);
        QaSessionService sessionService = new QaSessionService(sessions, turns, releases);
        QaTurnCompleter turnCompleter = new QaTurnCompleter(turns, sessions);
        QaTurnEventRegistry registry = new QaTurnEventRegistry(mapper);
        service = new QaTurnService(instances, turns, sessionService,
                new QaTurnCommand(instances, steps, turns, sessionService,
                        new QaScopedTokenService(turns, sessions, java.time.Duration.ofMinutes(10))),
                turnCompleter,
                new QaTurnRunner(instances, sessions, turns, builder, harness, registry, turnCompleter,
                        new QaOutputGuard()),
                registry, harness,
                // same-thread executor：runner 同步跑完，保持隔离断言时序
                new org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor() {
                    @Override
                    public void execute(Runnable task) {
                        task.run();
                    }
                }, new QaRateLimiter(false, 10, 5));
    }

    @Test
    void twoInstancesAreFullyIsolated() throws Exception {
        var outcomeA = service.ask(instanceA, USER, "cmd-a1", "a-step", "A 卡住了");
        var outcomeB = service.ask(instanceB, USER, "cmd-b1", null, "B 怎么做");

        // session 与 harnessSessionId 互异
        assertThat(outcomeA.accepted().qaSessionId()).isNotEqualTo(outcomeB.accepted().qaSessionId());
        assertThat(sessionStore).hasSize(2);
        List<QaSessionEntity> all = new ArrayList<>(sessionStore.values());
        assertThat(all.get(0).getHarnessSessionId()).isNotEqualTo(all.get(1).getHarnessSessionId());
        // Agent 侧只见 harnessSessionId，快照不含 user/task 主键
        for (QaAgentHarness.QaTurnRequest request : harness.requests) {
            assertThat(request.snapshotJson()).doesNotContain(USER)
                    .doesNotContain(instanceA.toString()).doesNotContain(instanceB.toString());
        }

        // 快照只含各自实例的数据
        String snapshotA = harness.requests.get(0).snapshotJson();
        String snapshotB = harness.requests.get(1).snapshotJson();
        assertThat(snapshotA).contains("Task A").contains("a-step").contains("digest-a")
                .doesNotContain("Task B").doesNotContain("b-step").doesNotContain("digest-b");
        assertThat(snapshotB).contains("Task B").contains("b-step").contains("digest-b")
                .doesNotContain("Task A").doesNotContain("a-step").doesNotContain("digest-a");
        // A 的快照带 A 的失败检查与 A 的操作；B 的快照干净
        assertThat(snapshotA).contains("A 的 bash 未找到").contains("apt install redis");
        assertThat(snapshotB).contains("ls").doesNotContain("apt install redis")
                .doesNotContain("A 的 bash 未找到");

        // 回答内容同样隔离（same-thread executor：ask 返回时轮次已终态）
        String answerA = turnsById.get(outcomeA.accepted().turnId()).getAssistantMessage();
        String answerB = turnsById.get(outcomeB.accepted().turnId()).getAssistantMessage();
        assertThat(answerA).contains("步骤A").doesNotContain("步骤B");
        assertThat(answerB).contains("步骤B").doesNotContain("步骤A");

        // 消费游标各自独立：A 第二轮 fromCursor=12（A 已消费），B 第二轮 fromCursor=5
        service.ask(instanceA, USER, "cmd-a2", null, "A 继续");
        service.ask(instanceB, USER, "cmd-b2", null, "B 继续");
        var nodeA2 = mapper.readTree(harness.requests.get(2).snapshotJson());
        var nodeB2 = mapper.readTree(harness.requests.get(3).snapshotJson());
        assertThat(nodeA2.path("activity").path("fromCursor").asLong()).isEqualTo(12);
        assertThat(nodeA2.path("activity").path("events")).hasSize(0);
        assertThat(nodeB2.path("activity").path("fromCursor").asLong()).isEqualTo(5);
        assertThat(nodeB2.path("activity").path("events")).hasSize(0);
        // 两个 session 的 lastActivityCursor 各归各
        QaSessionEntity sessionA = sessionStore.get(key(USER, instanceA, QaPolicy.VERSION));
        QaSessionEntity sessionB = sessionStore.get(key(USER, instanceB, QaPolicy.VERSION));
        assertThat(sessionA.getLastActivityCursor()).isEqualTo(12);
        assertThat(sessionB.getLastActivityCursor()).isEqualTo(5);
    }

    private TaskActivityEventEntity activityEvent(UUID instanceId, long cursor, String payloadJson) {
        TaskActivityEventEntity event = new TaskActivityEventEntity(UUID.randomUUID(), TENANT, instanceId, USER,
                null, "terminal.command.started", "SHELL_HOOK", "UNTRUSTED",
                "evt-" + cursor, payloadJson, Instant.now());
        ReflectionTestUtils.setField(event, "cursor", cursor);
        return event;
    }

    private static String key(String userId, UUID instanceId, String policyVersion) {
        return userId + "|" + instanceId + "|" + policyVersion;
    }
}
