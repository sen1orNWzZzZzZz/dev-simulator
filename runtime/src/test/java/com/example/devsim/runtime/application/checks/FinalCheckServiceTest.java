package com.example.devsim.runtime.application.checks;

import com.example.devsim.runtime.infrastructure.CheckRunRepository;
import com.example.devsim.runtime.infrastructure.StepInstanceRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.sandbox.application.SandboxCoordinator;
import com.example.devsim.shared.events.EventPublisher;
import com.example.devsim.task.application.TaskCatalogService;
import com.example.devsim.task.application.TaskYamlLoader;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** FinalCheckService：uk_check_run_active_final 并发冲突视为良性重复（ADR-001 P1 D-E）。 */
class FinalCheckServiceTest {

    private static final String USER = "student-1";
    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private CheckRunRepository runs;
    private ValidationExecutor executor;
    private FinalCheckService service;

    private UUID instanceId;
    private TaskInstanceEntity instance;

    private static final String FINAL_CHECK_YAML = """
            apiVersion: simulator.dev/v1alpha1
            kind: Task
            metadata: { id: final-check, version: 1.0.0, title: Final Check }
            learning:
              objectives: [验证 final 并发]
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
              finalChecks:
                - id: final-sentry
                  type: command.exists
                  params: { command: finalsentry }
            """;

    @BeforeEach
    void setUp() throws Exception {
        TaskInstanceRepository instances = mock(TaskInstanceRepository.class);
        StepInstanceRepository steps = mock(StepInstanceRepository.class);
        runs = mock(CheckRunRepository.class);
        TaskReleaseRepository releases = mock(TaskReleaseRepository.class);
        SandboxCoordinator coordinator = mock(SandboxCoordinator.class);
        EventPublisher events = mock(EventPublisher.class);
        executor = mock(ValidationExecutor.class);
        CheckResultPersister persister = mock(CheckResultPersister.class);
        StepCompletionService completion = new StepCompletionService(steps, events);

        instanceId = UUID.randomUUID();
        UUID releaseId = UUID.randomUUID();
        instance = new TaskInstanceEntity(instanceId, TENANT, USER, releaseId, "RUNNING", null);

        TaskYamlLoader loader = new TaskYamlLoader();
        String definitionJson = new ObjectMapper()
                .writeValueAsString(loader.readTree(FINAL_CHECK_YAML));
        TaskReleaseEntity release = new TaskReleaseEntity(
                releaseId, TENANT, UUID.randomUUID(), "1.0.0", "simulator.dev/v1alpha1", "digest", definitionJson);

        when(instances.findById(instanceId)).thenAnswer(inv -> Optional.of(instance));
        when(releases.findById(releaseId)).thenReturn(Optional.of(release));

        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));

        var tenantService = mock(com.example.devsim.tenant.application.TenantService.class);
        when(tenantService.platformTenantId()).thenReturn(TENANT);
        TaskCatalogService catalog = new TaskCatalogService(releases, loader, tenantService);
        service = new FinalCheckService(instances, steps, runs, releases, catalog,
                new ValidationPlanCompiler("120s"), executor, persister, completion,
                coordinator, events,
                mock(com.example.devsim.runtime.application.activity.ActivityRecorder.class),
                txManager);
    }

    @Test
    void concurrentFinalRunInsertConflictIsBenign() {
        // 另一并发触发已在跑 finalChecks（uk_check_run_active_final）→ 直接跳过，不执行、不报错
        when(runs.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("uk_check_run_active_final"));

        String status = service.runFinalChecks(instanceId);

        assertThat(status).isEqualTo("RUNNING");
        verify(executor, never()).execute(any(), any(), any(), any());
        assertThat(instance.getStatus()).isEqualTo("RUNNING");
    }
}
