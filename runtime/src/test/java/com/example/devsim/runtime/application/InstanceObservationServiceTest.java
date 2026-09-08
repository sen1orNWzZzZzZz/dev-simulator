package com.example.devsim.runtime.application;

import com.example.devsim.runtime.infrastructure.CheckExecutionEntity;
import com.example.devsim.runtime.infrastructure.CheckExecutionRepository;
import com.example.devsim.runtime.infrastructure.EvidenceEntity;
import com.example.devsim.runtime.infrastructure.EvidenceRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.sandbox.application.SandboxCoordinator;
import com.example.devsim.sandbox.infrastructure.SandboxInstanceEntity;
import com.example.devsim.shared.events.EventPublisher;
import com.example.devsim.shared.outbox.OutboxEventEntity;
import com.example.devsim.shared.outbox.OutboxEventRepository;
import com.example.devsim.task.application.TaskCatalogService;
import com.example.devsim.task.application.TaskYamlLoader;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 实例观察聚合测试：列表元数据、时间线/证据聚合、强杀审计事件。 */
class InstanceObservationServiceTest {

    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private TaskInstanceRepository instances;
    private SandboxCoordinator coordinator;
    private OutboxEventRepository outbox;
    private CheckExecutionRepository executions;
    private EvidenceRepository evidence;
    private TaskRuntimeService runtime;
    private EventPublisher events;
    private InstanceObservationService service;

    private UUID instanceId;
    private UUID releaseId;
    private TaskInstanceEntity instance;

    private static final String ONE_STEP_YAML = """
            apiVersion: simulator.dev/v1alpha1
            kind: Task
            metadata: { id: obs-task, version: 1.0.0, title: Observed Task }
            learning:
              objectives: [观察]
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
    void setUp() throws Exception {
        instances = mock(TaskInstanceRepository.class);
        TaskReleaseRepository releases = mock(TaskReleaseRepository.class);
        coordinator = mock(SandboxCoordinator.class);
        outbox = mock(OutboxEventRepository.class);
        executions = mock(CheckExecutionRepository.class);
        evidence = mock(EvidenceRepository.class);
        runtime = mock(TaskRuntimeService.class);
        events = mock(EventPublisher.class);

        instanceId = UUID.randomUUID();
        releaseId = UUID.randomUUID();
        instance = new TaskInstanceEntity(instanceId, TENANT, "student-1", releaseId, "RUNNING", null);

        String definitionJson = new ObjectMapper()
                .writeValueAsString(new TaskYamlLoader().readTree(ONE_STEP_YAML));
        TaskReleaseEntity release = new TaskReleaseEntity(
                releaseId, TENANT, UUID.randomUUID(), "1.0.0", "simulator.dev/v1alpha1", "digest", definitionJson);
        when(releases.findById(releaseId)).thenReturn(Optional.of(release));
        when(releases.findAllById(any())).thenReturn(List.of(release));

        var tenantService = mock(com.example.devsim.tenant.application.TenantService.class);
        when(tenantService.platformTenantId()).thenReturn(TENANT);
        service = new InstanceObservationService(instances, releases,
                new TaskCatalogService(releases, new TaskYamlLoader(), tenantService),
                coordinator, outbox, executions, evidence, runtime, events);
    }

    @Test
    void listMapsTaskMetadataAndSandboxStatus() {
        when(instances.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(instance));
        SandboxInstanceEntity sandbox = new SandboxInstanceEntity(
                UUID.randomUUID(), TENANT, instanceId, "docker-desktop", "READY");
        when(coordinator.statusOf(instanceId)).thenReturn(Optional.of(sandbox));

        var items = service.listInstances();

        assertThat(items).hasSize(1);
        var item = items.get(0);
        assertThat(item.taskKey()).isEqualTo("obs-task");
        assertThat(item.taskTitle()).isEqualTo("Observed Task");
        assertThat(item.userId()).isEqualTo("student-1");
        assertThat(item.sandboxStatus()).isEqualTo("READY");
    }

    @Test
    void detailAggregatesViewTimelineAndEvidence() {
        TaskRuntimeService.TaskInstanceView view = new TaskRuntimeService.TaskInstanceView(
                instanceId, "student-1", releaseId, "obs-task", "Observed Task", "1.0.0",
                "RUNNING", "READY", null, null, null, List.of());
        when(runtime.getView(instanceId, null)).thenReturn(view);
        when(coordinator.statusOf(instanceId)).thenReturn(Optional.empty());
        when(outbox.findByAggregateTypeAndAggregateIdOrderByOccurredAtAsc("task_instance", instanceId))
                .thenReturn(List.of(
                        new OutboxEventEntity(UUID.randomUUID(), "task_instance", instanceId,
                                "sandbox-status", "{\"status\":\"RUNNING\"}"),
                        new OutboxEventEntity(UUID.randomUUID(), "task_instance", instanceId,
                                "lease-warning", "{\"remainingSeconds\":42}")));
        CheckExecutionEntity exec = new CheckExecutionEntity(
                UUID.randomUUID(), TENANT, null, instanceId, UUID.randomUUID(), "c1", "MANUAL", "PASSED", null);
        when(executions.findByTaskInstanceIdOrderByStartedAtDesc(instanceId)).thenReturn(List.of(exec));
        when(evidence.findByCheckExecutionId(exec.getId())).thenReturn(List.of(
                new EvidenceEntity(UUID.randomUUID(), TENANT, exec.getId(), "command-output",
                        "/usr/bin/bash", "\"ok\"", "PUBLIC", false)));

        var detail = service.detail(instanceId);

        assertThat(detail.view().taskKey()).isEqualTo("obs-task");
        assertThat(detail.timeline()).extracting(InstanceObservationService.TimelineEntry::eventType)
                .containsExactly("sandbox-status", "lease-warning");
        assertThat(detail.evidence()).hasSize(1);
        assertThat(detail.evidence().get(0).summary()).isEqualTo("/usr/bin/bash");
        assertThat(detail.sandboxStatus()).isNull(); // 无沙箱行时留空而非报错
    }

    @Test
    void forceTerminatePublishesAdminAuditEvent() {
        TaskRuntimeService.TaskInstanceView view = new TaskRuntimeService.TaskInstanceView(
                instanceId, "student-1", releaseId, "obs-task", "Observed Task", "1.0.0",
                "TERMINATED", "DESTROYED", null, null, null, List.of());
        when(runtime.terminate(instanceId, null)).thenReturn(view);

        var result = service.forceTerminate(instanceId, "admin");

        assertThat(result.status()).isEqualTo("TERMINATED");
        verify(runtime).terminate(instanceId, null); // 跳过 owner 校验
        verify(events).publish(eq("task_instance"), eq(instanceId), eq("admin-action"),
                eq(java.util.Map.of("action", "force-terminate", "actor", "admin")));
    }
}
