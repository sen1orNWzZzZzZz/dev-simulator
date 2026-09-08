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
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 续租策略测试（docs §5.4）：仅 RUNNING、单次封顶 maxRenewMinutes、
 * 自 startedAt 起总时长封顶 maxTotalHours、续出预警窗口后重置预警标记。
 */
class TaskRuntimeServiceRenewTest {

    private static final String USER = "student-1";
    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private TaskInstanceRepository instances;
    private SandboxCoordinator coordinator;
    private EventPublisher events;
    private TaskRuntimeService service;

    private UUID instanceId;
    private UUID releaseId;
    private TaskInstanceEntity instance;

    private static final String ONE_STEP_YAML = """
            apiVersion: simulator.dev/v1alpha1
            kind: Task
            metadata: { id: renew-task, version: 1.0.0, title: Renew }
            learning:
              objectives: [验证续租]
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
        StepInstanceRepository steps = mock(StepInstanceRepository.class);
        CheckExecutionRepository executions = mock(CheckExecutionRepository.class);
        TaskReleaseRepository releases = mock(TaskReleaseRepository.class);
        coordinator = mock(SandboxCoordinator.class);
        events = mock(EventPublisher.class);

        instanceId = UUID.randomUUID();
        releaseId = UUID.randomUUID();
        instance = new TaskInstanceEntity(instanceId, TENANT, USER, releaseId, "RUNNING", null);

        TaskYamlLoader loader = new TaskYamlLoader();
        String definitionJson = new ObjectMapper()
                .writeValueAsString(loader.readTree(ONE_STEP_YAML));
        TaskReleaseEntity release = new TaskReleaseEntity(
                releaseId, TENANT, UUID.randomUUID(), "1.0.0", "simulator.dev/v1alpha1", "digest", definitionJson);

        when(instances.findById(instanceId)).thenReturn(Optional.of(instance));
        when(releases.findById(releaseId)).thenReturn(Optional.of(release));
        when(steps.findByTaskInstanceId(instanceId)).thenReturn(List.of());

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

    private void markRunning(Instant startedAt, Instant expiresAt) {
        instance.markRunning(UUID.randomUUID(), expiresAt);
        ReflectionTestUtils.setField(instance, "startedAt", startedAt);
    }

    @Test
    void renewExtendsFromCurrentExpiryAndResetsWarningFlag() {
        Instant expiresAt = Instant.now().plus(Duration.ofMinutes(3));
        markRunning(Instant.now().minus(Duration.ofMinutes(10)), expiresAt);
        instance.setLeaseWarningSent(true);

        var view = service.renew(instanceId, USER, 30);

        assertThat(instance.getExpiresAt())
                .isBetween(expiresAt.plus(Duration.ofMinutes(29)), expiresAt.plus(Duration.ofMinutes(31)));
        assertThat(instance.isLeaseWarningSent()).isFalse(); // 续出预警窗口，允许再次预警
        assertThat(view.expiresAt()).isEqualTo(instance.getExpiresAt());
        verify(coordinator).extendLease(eq(instanceId), any(Instant.class));
        verify(events).publish(eq("task_instance"), eq(instanceId), eq("lease-renewed"), any());
    }

    @Test
    void renewDefaultsToThirtyMinutes() {
        Instant expiresAt = Instant.now().plus(Duration.ofMinutes(10));
        markRunning(Instant.now(), expiresAt);

        service.renew(instanceId, USER, null);

        assertThat(instance.getExpiresAt())
                .isBetween(expiresAt.plus(Duration.ofMinutes(29)), expiresAt.plus(Duration.ofMinutes(31)));
    }

    @Test
    void renewClampsSingleExtensionToMaxRenewMinutes() {
        Instant expiresAt = Instant.now().plus(Duration.ofMinutes(10));
        markRunning(Instant.now(), expiresAt);

        service.renew(instanceId, USER, 120);

        assertThat(instance.getExpiresAt())
                .isBetween(expiresAt.plus(Duration.ofMinutes(59)), expiresAt.plus(Duration.ofMinutes(61)));
    }

    @Test
    void renewClampsToTotalLeaseCapFromStart() {
        Instant startedAt = Instant.now().minus(Duration.ofHours(7).plusMinutes(40));
        Instant expiresAt = Instant.now().plus(Duration.ofMinutes(10));
        markRunning(startedAt, expiresAt);

        service.renew(instanceId, USER, 60);

        // 总量封顶：startedAt + 8h（= 约 now+20m），而非 expiresAt + 60m
        Instant cap = startedAt.plus(Duration.ofHours(8));
        assertThat(instance.getExpiresAt())
                .isBetween(cap.minus(Duration.ofSeconds(5)), cap.plus(Duration.ofSeconds(5)));
    }

    @Test
    void renewRejectsWhenTotalCapExhausted() {
        markRunning(Instant.now().minus(Duration.ofHours(9)), Instant.now().plus(Duration.ofMinutes(10)));

        assertThatThrownBy(() -> service.renew(instanceId, USER, 30))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("cap");
    }

    @Test
    void renewRejectsNonRunningInstance() {
        instance.transitionTo("TERMINATED");

        assertThatThrownBy(() -> service.renew(instanceId, USER, 30))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("RUNNING");
    }

    @Test
    void renewRejectsNonPositiveMinutes() {
        markRunning(Instant.now(), Instant.now().plus(Duration.ofMinutes(10)));

        assertThatThrownBy(() -> service.renew(instanceId, USER, 0))
                .isInstanceOf(ApiException.class);
    }
}
