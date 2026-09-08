package com.example.devsim.runtime.application.checks;

import com.example.devsim.runtime.infrastructure.CheckRunEntity;
import com.example.devsim.runtime.infrastructure.CheckRunRepository;
import com.example.devsim.runtime.infrastructure.StepInstanceEntity;
import com.example.devsim.runtime.infrastructure.StepInstanceRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.shared.events.EventPublisher;
import com.example.devsim.task.application.TaskCatalogService;
import com.example.devsim.task.application.TaskYamlLoader;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** CheckCommandService（TX-A）：幂等重放、活动冲突 409、并发唯一约束映射。 */
class CheckCommandServiceTest {

    private static final String USER = "student-1";
    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private TaskInstanceRepository instances;
    private StepInstanceRepository steps;
    private CheckRunRepository runs;
    private CheckCommandService service;

    private UUID instanceId;
    private TaskInstanceEntity instance;
    private StepInstanceEntity step1;

    private static final String ONE_STEP_YAML = """
            apiVersion: simulator.dev/v1alpha1
            kind: Task
            metadata: { id: one-step, version: 1.0.0, title: One Step }
            learning:
              objectives: [验证 TX-A]
            environment:
              sandbox: { image: simulator/java-dev:21 }
            steps:
              - id: step-one
                title: Step One
                objective: bash 可用
                instructions: noop
                completion:
                  all:
                    - check: { id: c1, type: command.exists, params: { command: bash } }
            completion:
              requiredSteps: [step-one]
            """;

    @BeforeEach
    void setUp() throws Exception {
        instances = mock(TaskInstanceRepository.class);
        steps = mock(StepInstanceRepository.class);
        runs = mock(CheckRunRepository.class);
        TaskReleaseRepository releases = mock(TaskReleaseRepository.class);
        EventPublisher events = mock(EventPublisher.class);

        instanceId = UUID.randomUUID();
        UUID releaseId = UUID.randomUUID();
        instance = new TaskInstanceEntity(instanceId, TENANT, USER, releaseId, "RUNNING", null);
        step1 = new StepInstanceEntity(UUID.randomUUID(), TENANT, instanceId, "step-one", "AVAILABLE");

        TaskYamlLoader loader = new TaskYamlLoader();
        String definitionJson = new ObjectMapper()
                .writeValueAsString(loader.readTree(ONE_STEP_YAML));
        TaskReleaseEntity release = new TaskReleaseEntity(
                releaseId, TENANT, UUID.randomUUID(), "1.0.0", "simulator.dev/v1alpha1", "digest", definitionJson);

        when(instances.findById(instanceId)).thenReturn(Optional.of(instance));
        when(steps.findByTaskInstanceIdAndStepKey(instanceId, "step-one")).thenReturn(Optional.of(step1));
        when(releases.findById(releaseId)).thenReturn(Optional.of(release));
        when(runs.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));

        var tenantService = mock(com.example.devsim.tenant.application.TenantService.class);
        when(tenantService.platformTenantId()).thenReturn(TENANT);
        TaskCatalogService catalog = new TaskCatalogService(releases, loader, tenantService);
        service = new CheckCommandService(instances, steps, runs, releases, catalog,
                new ValidationPlanCompiler("120s"), events,
                mock(com.example.devsim.runtime.application.activity.ActivityRecorder.class),
                new ObjectMapper());
    }

    @Test
    void terminalRunWithSameCommandIdReplays() {
        CheckRunEntity done = new CheckRunEntity(
                UUID.randomUUID(), TENANT, instanceId, step1.getId(), "MANUAL", "QUEUED", "cmd-1");
        done.markRunning();
        done.finish("PASSED");
        when(runs.findByTaskInstanceIdAndCommandId(instanceId, "cmd-1")).thenReturn(Optional.of(done));

        var outcome = service.begin(instanceId, "step-one", "cmd-1", USER);

        assertThat(outcome.replayed()).isTrue();
        assertThat(outcome.run().getId()).isEqualTo(done.getId());
        verify(runs, never()).saveAndFlush(any()); // 重放不产生写入
        assertThat(step1.getStatus()).isEqualTo("AVAILABLE"); // 步骤未推进
    }

    @Test
    void activeRunWithSameCommandIdConflicts() {
        CheckRunEntity active = new CheckRunEntity(
                UUID.randomUUID(), TENANT, instanceId, step1.getId(), "MANUAL", "RUNNING", "cmd-1");
        when(runs.findByTaskInstanceIdAndCommandId(instanceId, "cmd-1")).thenReturn(Optional.of(active));

        assertThatThrownBy(() -> service.begin(instanceId, "step-one", "cmd-1", USER))
                .isInstanceOf(com.example.devsim.shared.error.ApiException.class)
                .hasMessageContaining("already running");
    }

    @Test
    void concurrentDifferentCommandIdMapsUniqueViolationTo409() {
        // uk_check_run_active_step：不同 commandId 并发触发同一步骤 → insert 冲突 → 409
        when(runs.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("uk_check_run_active_step"));

        assertThatThrownBy(() -> service.begin(instanceId, "step-one", "cmd-race", USER))
                .isInstanceOf(com.example.devsim.shared.error.ApiException.class)
                .hasMessageContaining("already running");
    }

    @Test
    void newRunCarriesPlanSnapshotAndStepMovesToChecking() {
        var outcome = service.begin(instanceId, "step-one", "cmd-new", USER);

        assertThat(outcome.replayed()).isFalse();
        assertThat(outcome.run().getStatus()).isEqualTo("RUNNING");
        assertThat(outcome.run().getPlanJson()).contains("command.exists").contains("PT5S");
        assertThat(outcome.plan().checks()).hasSize(1);
        assertThat(step1.getStatus()).isEqualTo("CHECKING");
        assertThat(step1.getAttemptCount()).isEqualTo(1);
    }
}
