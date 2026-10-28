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
import com.fasterxml.jackson.databind.ObjectMapper;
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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 启动/重置策略（CR P1-5、P2-7）：每用户活跃实例上限、仅 PUBLISHED 可新建、
 * DEPRECATED 版本的历史实例可 reset 重建但不可新建。
 */
class TaskRuntimeServiceStartTest {

    private static final String USER = "student-1";
    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private TaskInstanceRepository instances;
    private SandboxCoordinator coordinator;
    private TaskRuntimeService service;
    private TaskReleaseEntity release;
    private UUID releaseId;
    /** instances.save/findById 的内存替身。 */
    private final Map<UUID, TaskInstanceEntity> store = new HashMap<>();

    private static final String ONE_STEP_YAML = """
            apiVersion: simulator.dev/v1alpha1
            kind: Task
            metadata: { id: start-task, version: 1.0.0, title: Start }
            learning:
              objectives: [验证启动策略]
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
        com.example.devsim.tenant.application.TenantContext.set(new com.example.devsim.tenant.application.TenantContext(
                null, "tester", "STUDENT", TENANT, "personal-tester", "PERSONAL", null,
                java.util.List.of(), java.util.Set.of(), java.util.Set.of()));
    }

    @org.junit.jupiter.api.AfterEach
    void clearTenantContext() {
        com.example.devsim.tenant.application.TenantContext.clear();
    }

    @BeforeEach
    void setUp() throws Exception {
        instances = mock(TaskInstanceRepository.class);
        StepInstanceRepository steps = mock(StepInstanceRepository.class);
        CheckExecutionRepository executions = mock(CheckExecutionRepository.class);
        TaskReleaseRepository releases = mock(TaskReleaseRepository.class);
        coordinator = mock(SandboxCoordinator.class);
        EventPublisher events = mock(EventPublisher.class);

        store.clear();
        releaseId = UUID.randomUUID();
        TaskYamlLoader loader = new TaskYamlLoader();
        String definitionJson = new ObjectMapper()
                .writeValueAsString(loader.readTree(ONE_STEP_YAML));
        release = new TaskReleaseEntity(
                releaseId, TENANT, UUID.randomUUID(), "1.0.0", "simulator.dev/v1alpha1", "digest", definitionJson);
        release.setStatus("PUBLISHED");

        when(instances.save(any())).thenAnswer(inv -> {
            TaskInstanceEntity e = inv.getArgument(0);
            store.put(e.getId(), e);
            return e;
        });
        when(instances.findById(any())).thenAnswer(inv -> Optional.ofNullable(store.get(inv.getArgument(0))));
        when(releases.findById(releaseId)).thenReturn(Optional.of(release));
        when(steps.findByTaskInstanceId(any())).thenReturn(List.of());
        when(coordinator.statusOf(any())).thenReturn(Optional.empty());
        when(instances.findFirstByTenantIdAndUserIdAndReleaseIdAndStatusInOrderByCreatedAtDesc(any(), any(), any(), any()))
                .thenReturn(Optional.empty());

        var tenantService = mock(com.example.devsim.tenant.application.TenantService.class);
        when(tenantService.platformTenantId()).thenReturn(TENANT);
        TaskCatalogService catalog = new TaskCatalogService(releases, loader, tenantService);
        service = new TaskRuntimeService(instances, steps, executions, releases, catalog,
                coordinator, events,
                mock(com.example.devsim.runtime.application.activity.ActivityRecorder.class),
                tenantService,
                mock(ApplicationEventPublisher.class),
                60, 8, "5m", 3);
    }

    @Test
    void startRejectsWhenActiveInstanceCapReached() {
        when(instances.countByTenantIdAndUserIdAndStatusIn(eq(TENANT), eq(USER), any())).thenReturn(3L);

        assertThatThrownBy(() -> service.start(USER, releaseId, null))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Active instance limit");
        assertThat(store).isEmpty(); // 未创建实例
    }

    @Test
    void authorPreviewCanStartDraftAndResetWithoutBecomingLearningEvidence() {
        release.setStatus("DRAFT");
        var preview = service.startAuthorPreview(USER, releaseId, "preview-key");
        assertThat(preview.usagePurpose()).isEqualTo("AUTHOR_PREVIEW");
        assertThat(preview.assignmentId()).isNull();
        assertThat(store.get(preview.instanceId()).getUsagePurpose()).isEqualTo("AUTHOR_PREVIEW");
        store.get(preview.instanceId()).transitionTo("TERMINATED");
        var reset = service.reset(preview.instanceId(),USER);
        assertThat(reset.usagePurpose()).isEqualTo("AUTHOR_PREVIEW");
    }

    @Test
    void formalAssignmentCannotBypassAttemptLimitsThroughGenericReset() {
        var formal = new TaskInstanceEntity(UUID.randomUUID(),TENANT,USER,releaseId,"RUNNING",null);
        formal.attachTeachingContext("COURSE_ASSIGNMENT",UUID.randomUUID(),UUID.randomUUID());
        store.put(formal.getId(),formal);
        assertThatThrownBy(() -> service.reset(formal.getId(),USER)).isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException)error).code()).isEqualTo("ASSIGNMENT_RESET_REQUIRED"));
        assertThat(formal.getStatus()).isEqualTo("RUNNING");
    }

    @Test
    void startRejectsNonPublishedRelease() {
        release.setStatus("DRAFT");
        when(instances.countByTenantIdAndUserIdAndStatusIn(eq(TENANT), eq(USER), any())).thenReturn(0L);

        assertThatThrownBy(() -> service.start(USER, releaseId, null))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("PUBLISHED");
    }

    @Test
    void startProvisionsWhenBelowCap() {
        when(instances.countByTenantIdAndUserIdAndStatusIn(eq(TENANT), eq(USER), any())).thenReturn(2L);

        var view = service.start(USER, releaseId, null);

        assertThat(view.status()).isEqualTo("PROVISIONING");
        assertThat(store).hasSize(1);
    }

    @Test
    void resetRebuildsInstanceOfDeprecatedRelease() {
        release.setStatus("DEPRECATED"); // 弃用后不可新建，但历史实例可重置
        TaskInstanceEntity old = new TaskInstanceEntity(UUID.randomUUID(), TENANT, USER, releaseId, "TERMINATED", null);
        store.put(old.getId(), old);
        when(instances.countByTenantIdAndUserIdAndStatusIn(eq(TENANT), eq(USER), any())).thenReturn(0L);

        var view = service.reset(old.getId(), USER);

        assertThat(view.instanceId()).isNotEqualTo(old.getId());
        assertThat(view.status()).isEqualTo("PROVISIONING");
        assertThat(store).hasSize(2);
    }

    @Test
    void startResumesActiveInstanceInsteadOfCreatingNew() {
        // 退出实验再进入：租约期内已有 RUNNING 实例 → 直接复用，不新建沙箱
        TaskInstanceEntity running = new TaskInstanceEntity(UUID.randomUUID(), TENANT, USER, releaseId, "RUNNING", null);
        store.put(running.getId(), running);
        when(instances.findFirstByTenantIdAndUserIdAndReleaseIdAndStatusInOrderByCreatedAtDesc(
                        eq(TENANT), eq(USER), eq(releaseId), any()))
                .thenReturn(Optional.of(running));

        var view = service.start(USER, releaseId, null);

        assertThat(view.instanceId()).isEqualTo(running.getId());
        assertThat(store).hasSize(1); // 未新建
    }

    @Test
    void startResumesActiveInstanceEvenWhenReleaseDeprecated() {
        // DEPRECATED 版本的运行中实例仍应可重连（重连早于 PUBLISHED 校验）
        release.setStatus("DEPRECATED");
        TaskInstanceEntity running = new TaskInstanceEntity(UUID.randomUUID(), TENANT, USER, releaseId, "RUNNING", null);
        store.put(running.getId(), running);
        when(instances.findFirstByTenantIdAndUserIdAndReleaseIdAndStatusInOrderByCreatedAtDesc(
                        eq(TENANT), eq(USER), eq(releaseId), any()))
                .thenReturn(Optional.of(running));

        var view = service.start(USER, releaseId, null);

        assertThat(view.instanceId()).isEqualTo(running.getId());
    }

    @Test
    void resetDoesNotResumeOtherActiveInstance() {
        // reset = 显式重建：即使存在其他活跃实例（历史遗留数据）也必须新建
        TaskInstanceEntity other = new TaskInstanceEntity(UUID.randomUUID(), TENANT, USER, releaseId, "RUNNING", null);
        store.put(other.getId(), other);
        TaskInstanceEntity old = new TaskInstanceEntity(UUID.randomUUID(), TENANT, USER, releaseId, "TERMINATED", null);
        store.put(old.getId(), old);
        when(instances.countByTenantIdAndUserIdAndStatusIn(eq(TENANT), eq(USER), any())).thenReturn(1L);

        var view = service.reset(old.getId(), USER);

        assertThat(view.instanceId()).isNotEqualTo(other.getId());
        assertThat(store).hasSize(3);
    }
}
