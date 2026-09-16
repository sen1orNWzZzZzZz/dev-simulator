package com.example.devsim.runtime.application;

import com.example.devsim.runtime.infrastructure.CheckExecutionRepository;
import com.example.devsim.runtime.infrastructure.StepInstanceRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.sandbox.application.SandboxCoordinator;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.shared.events.EventPublisher;
import com.example.devsim.task.application.TaskCatalogService;
import com.example.devsim.task.application.TaskYamlLoader;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.example.devsim.tenant.application.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * BE-001（实施方案 §7.2 不变量 6 / 场景 A）：
 * - 同一学员对绑定同一 release 的两份作业得到两个独立实例；
 * - 自由练习实例永远不会被正式作业复用/重挂；
 * - 幂等键越界（指向另一 Attempt）→ 409；
 * - 同 Attempt 断线重连恢复同一实例；
 * - 非 PUBLISHED release 拒绝启动。
 */
class TaskRuntimeServiceStartForAttemptTest {

    private static final String USER = "student-1";
    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ASSIGNMENT_A = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID ASSIGNMENT_B = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID SUBMISSION_A = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    private static final UUID SUBMISSION_B = UUID.fromString("00000000-0000-0000-0000-0000000000b2");

    private TaskInstanceRepository instances;
    private TaskRuntimeService service;
    private TaskReleaseEntity release;
    private UUID releaseId;
    private final Map<UUID, TaskInstanceEntity> store = new HashMap<>();

    private static final String ONE_STEP_YAML = """
            apiVersion: simulator.dev/v1alpha1
            kind: Task
            metadata: { id: attempt-task, version: 1.0.0, title: Attempt }
            learning:
              objectives: [验证 Attempt 实例隔离]
            environment:
              sandbox: { image: simulator/java-dev:21 }
            steps:
              - id: only-step
                title: Only
                objective: noop
                instructions: noop
                completion:
                  all:
                    - check: { id: c1, type: command.exists, params: { command: bash } }
            completion:
              requiredSteps: [only-step]
            """;

    @BeforeEach
    void setTenantContext() {
        TenantContext.set(new TenantContext(null, "tester", "STUDENT", TENANT, "school-a",
                "EDUCATION", null, List.of(), java.util.Set.of(), java.util.Set.of()));
    }

    @AfterEach
    void clearTenantContext() {
        TenantContext.clear();
    }

    @BeforeEach
    void setUp() throws Exception {
        instances = mock(TaskInstanceRepository.class);
        StepInstanceRepository steps = mock(StepInstanceRepository.class);
        CheckExecutionRepository executions = mock(CheckExecutionRepository.class);
        TaskReleaseRepository releases = mock(TaskReleaseRepository.class);
        SandboxCoordinator coordinator = mock(SandboxCoordinator.class);
        EventPublisher events = mock(EventPublisher.class);

        store.clear();
        releaseId = UUID.randomUUID();
        TaskYamlLoader loader = new TaskYamlLoader();
        String definitionJson = new ObjectMapper().writeValueAsString(loader.readTree(ONE_STEP_YAML));
        release = new TaskReleaseEntity(releaseId, TENANT, UUID.randomUUID(), "1.0.0",
                "simulator.dev/v1alpha1", "digest", definitionJson);
        release.setStatus("PUBLISHED");

        when(instances.save(any())).thenAnswer(inv -> {
            TaskInstanceEntity e = inv.getArgument(0);
            store.put(e.getId(), e);
            return e;
        });
        when(instances.findById(any())).thenAnswer(inv -> Optional.ofNullable(store.get(inv.getArgument(0))));
        when(instances.findByTenantIdAndUserIdAndIdempotencyKey(any(), any(), any())).thenAnswer(inv ->
                store.values().stream()
                        .filter(i -> i.getTenantId().equals(inv.getArgument(0))
                                && i.getUserId().equals(inv.getArgument(1))
                                && java.util.Objects.equals(i.getIdempotencyKey(), inv.getArgument(2)))
                        .findFirst());
        when(instances.findFirstByTenantIdAndUserIdAndAssignmentIdAndStatusInOrderByCreatedAtDesc(
                any(), any(), any(), any())).thenAnswer(inv ->
                store.values().stream()
                        .filter(i -> i.getTenantId().equals(inv.getArgument(0))
                                && i.getUserId().equals(inv.getArgument(1))
                                && inv.getArgument(2).equals(i.getAssignmentId())
                                && ((List<String>) inv.getArgument(3)).contains(i.getStatus()))
                        .findFirst());
        when(instances.countByTenantIdAndUserIdAndStatusIn(any(), any(), any())).thenAnswer(inv ->
                store.values().stream()
                        .filter(i -> i.getTenantId().equals(inv.getArgument(0))
                                && i.getUserId().equals(inv.getArgument(1))
                                && ((List<String>) inv.getArgument(2)).contains(i.getStatus()))
                        .count());
        when(instances.countByTenantIdAndSubmissionId(any(), any())).thenAnswer(inv ->
                store.values().stream()
                        .filter(i -> i.getTenantId().equals(inv.getArgument(0))
                                && inv.getArgument(1).equals(i.getSubmissionId()))
                        .count());
        when(releases.findById(releaseId)).thenReturn(Optional.of(release));
        when(steps.findByTaskInstanceId(any())).thenReturn(List.of());
        when(coordinator.statusOf(any())).thenReturn(Optional.empty());

        var tenantService = mock(com.example.devsim.tenant.application.TenantService.class);
        when(tenantService.platformTenantId()).thenReturn(TENANT);
        TaskCatalogService catalog = new TaskCatalogService(releases, loader, tenantService);
        service = new TaskRuntimeService(instances, steps, executions, releases, catalog,
                coordinator, events,
                mock(com.example.devsim.runtime.application.activity.ActivityRecorder.class),
                tenantService, mock(ApplicationEventPublisher.class),
                60, 8, "5m", 10);
    }

    @Test
    void twoAssignmentsOnSameReleaseGetTwoIndependentInstances() {
        var viewA = service.startForAttempt(USER, releaseId, ASSIGNMENT_A, SUBMISSION_A,
                3, "COURSE_ASSIGNMENT", "asg:A");
        // A 的实例已 CREATED（非活跃状态集合外）→ B 恢复查找不命中，新建
        var viewB = service.startForAttempt(USER, releaseId, ASSIGNMENT_B, SUBMISSION_B,
                3, "COURSE_ASSIGNMENT", "asg:B");

        assertThat(viewB.instanceId()).isNotEqualTo(viewA.instanceId());
        TaskInstanceEntity a = store.get(viewA.instanceId());
        TaskInstanceEntity b = store.get(viewB.instanceId());
        assertThat(a.getAssignmentId()).isEqualTo(ASSIGNMENT_A);
        assertThat(a.getSubmissionId()).isEqualTo(SUBMISSION_A);
        assertThat(b.getAssignmentId()).isEqualTo(ASSIGNMENT_B);
        assertThat(b.getSubmissionId()).isEqualTo(SUBMISSION_B);
        // 绑定不可被重挂到另一 Attempt
        assertThatThrownBy(() -> a.attachTeachingContext("COURSE_ASSIGNMENT", ASSIGNMENT_B, SUBMISSION_B))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void practiceInstanceNeverReusedForFormalAssignment() {
        // 自由练习实例（无教学上下文，RUNNING 活跃）
        TaskInstanceEntity practice = new TaskInstanceEntity(UUID.randomUUID(), TENANT, USER,
                releaseId, "RUNNING", null);
        store.put(practice.getId(), practice);

        var view = service.startForAttempt(USER, releaseId, ASSIGNMENT_A, SUBMISSION_A,
                3, "COURSE_ASSIGNMENT", "asg:A");

        assertThat(view.instanceId()).isNotEqualTo(practice.getId());
        // 练习实例未被挂上任何教学上下文（自由练习永远不能绑定正式 Submission）
        assertThat(practice.getAssignmentId()).isNull();
        assertThat(practice.getSubmissionId()).isNull();
        assertThat(practice.getUsagePurpose()).isEqualTo("PERSONAL_PRACTICE");
        // 新实例是 Attempt 专属
        TaskInstanceEntity attempt = store.get(view.instanceId());
        assertThat(attempt.getAssignmentId()).isEqualTo(ASSIGNMENT_A);
        assertThat(attempt.getSubmissionId()).isEqualTo(SUBMISSION_A);
    }

    @Test
    void idempotencyKeyReusedAcrossAttemptsConflict() {
        service.startForAttempt(USER, releaseId, ASSIGNMENT_A, SUBMISSION_A,
                3, "COURSE_ASSIGNMENT", "same-key");
        // 同键 + 同 Attempt：幂等重放
        var replay = service.startForAttempt(USER, releaseId, ASSIGNMENT_A, SUBMISSION_A,
                3, "COURSE_ASSIGNMENT", "same-key");
        assertThat(store.values().stream()
                .filter(i -> "same-key".equals(i.getIdempotencyKey())).count()).isEqualTo(1);
        assertThat(replay.instanceId()).isNotNull();
        // 同键但指向另一 Attempt → 409（不得静默错挂）
        assertThatThrownBy(() -> service.startForAttempt(USER, releaseId, ASSIGNMENT_B, SUBMISSION_B,
                3, "COURSE_ASSIGNMENT", "same-key"))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED"));
    }

    @Test
    void resumeWithinSameAttemptReturnsActiveInstance() {
        var first = service.startForAttempt(USER, releaseId, ASSIGNMENT_A, SUBMISSION_A,
                3, "COURSE_ASSIGNMENT", null);
        store.get(first.instanceId()).transitionTo("RUNNING"); // 沙箱就绪
        // 断线重连（无幂等键）：同 Attempt 恢复同一实例，不新建
        var resumed = service.startForAttempt(USER, releaseId, ASSIGNMENT_A, SUBMISSION_A,
                3, "COURSE_ASSIGNMENT", null);
        assertThat(resumed.instanceId()).isEqualTo(first.instanceId());
        assertThat(store).hasSize(1);
    }

    @Test
    void draftReleaseRejected() {
        release.setStatus("DRAFT");
        assertThatThrownBy(() -> service.startForAttempt(USER, releaseId, ASSIGNMENT_A, SUBMISSION_A,
                3, "COURSE_ASSIGNMENT", null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("ASSIGNMENT_RELEASE_NOT_PUBLISHED"));
    }

    @Test
    void attemptLimitBlocksNewInstanceAfterLimit() {
        var first = service.startForAttempt(USER, releaseId, ASSIGNMENT_A, SUBMISSION_A,
                1, "COURSE_ASSIGNMENT", null);
        // 实例被回收（EXPIRED 不在活跃集合）→ 恢复不命中，将新建第二个实例
        store.get(first.instanceId()).transitionTo("EXPIRED");
        assertThatThrownBy(() -> service.startForAttempt(USER, releaseId, ASSIGNMENT_A, SUBMISSION_A,
                1, "COURSE_ASSIGNMENT", null))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.code()).isEqualTo("ATTEMPT_LIMIT_EXCEEDED");
                    assertThat(e.details()).containsEntry("limit", 1);
                });
        assertThat(store).hasSize(1);
    }

    @Test
    void attemptLimitNotConsumedByResumeOrReplay() {
        var first = service.startForAttempt(USER, releaseId, ASSIGNMENT_A, SUBMISSION_A,
                1, "COURSE_ASSIGNMENT", "k1");
        store.get(first.instanceId()).transitionTo("RUNNING");
        // 活跃实例恢复不消耗 Attempt：limit=1 时仍可恢复
        var resumed = service.startForAttempt(USER, releaseId, ASSIGNMENT_A, SUBMISSION_A,
                1, "COURSE_ASSIGNMENT", null);
        assertThat(resumed.instanceId()).isEqualTo(first.instanceId());
        // 幂等重放同样不消耗
        var replay = service.startForAttempt(USER, releaseId, ASSIGNMENT_A, SUBMISSION_A,
                1, "COURSE_ASSIGNMENT", "k1");
        assertThat(replay.instanceId()).isEqualTo(first.instanceId());
        assertThat(store).hasSize(1);
    }
}
