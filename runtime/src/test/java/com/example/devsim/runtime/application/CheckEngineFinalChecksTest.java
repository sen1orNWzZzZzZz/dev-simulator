package com.example.devsim.runtime.application;

import com.example.devsim.checker.domain.AssertionEngine;
import com.example.devsim.checker.domain.CheckerRegistry;
import com.example.devsim.checker.infrastructure.CommandExistsChecker;
import com.example.devsim.runtime.application.checks.CheckCommandService;
import com.example.devsim.runtime.application.checks.CheckResultPersister;
import com.example.devsim.runtime.application.checks.FinalCheckService;
import com.example.devsim.runtime.application.checks.NativeCheckerExecutor;
import com.example.devsim.runtime.application.checks.StepCompletionService;
import com.example.devsim.runtime.application.checks.ValidationExecutor;
import com.example.devsim.runtime.application.checks.ValidationPlanCompiler;
import com.example.devsim.runtime.infrastructure.CheckExecutionRepository;
import com.example.devsim.runtime.infrastructure.CheckRunEntity;
import com.example.devsim.runtime.infrastructure.CheckRunRepository;
import com.example.devsim.runtime.infrastructure.EvidenceRepository;
import com.example.devsim.runtime.infrastructure.StepInstanceEntity;
import com.example.devsim.runtime.infrastructure.StepInstanceRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.sandbox.application.SandboxCoordinator;
import com.example.devsim.sandbox.domain.SandboxExecutor;
import com.example.devsim.shared.events.EventPublisher;
import com.example.devsim.task.application.TaskCatalogService;
import com.example.devsim.task.application.TaskYamlLoader;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * finalChecks 闭环（CR P1-1 + ADR-001 D6）：所有必做步骤 PASSED 后 FinalCheckService
 * 以 SYSTEM run（stepInstanceId=null）执行 finalChecks；未过时最后一个必做步骤退回
 * IN_PROGRESS（学员可修复环境后重跑该步骤再次触发 finalChecks），实例保持 RUNNING——
 * 否则实例永远卡死在"步骤全过但未完成"。
 */
class CheckEngineFinalChecksTest {

    private static final String USER = "student-1";
    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private CheckEngine engine;
    private TaskInstanceEntity instance;
    private StepInstanceEntity step1;
    private CheckRunRepository runs;
    /** 模拟"学员修复环境"：置 true 后 finalChecks 的目标命令变为可用。 */
    private final AtomicBoolean finalCheckTargetReady = new AtomicBoolean(false);
    private final Map<UUID, CheckRunEntity> runStore = new HashMap<>();

    private static final String FINAL_CHECK_YAML = """
            apiVersion: simulator.dev/v1alpha1
            kind: Task
            metadata: { id: final-check, version: 1.0.0, title: Final Check }
            learning:
              objectives: [验证 finalChecks 回退]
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
        CheckExecutionRepository executions = mock(CheckExecutionRepository.class);
        runs = mock(CheckRunRepository.class);
        EvidenceRepository evidence = mock(EvidenceRepository.class);
        TaskReleaseRepository releases = mock(TaskReleaseRepository.class);
        SandboxCoordinator coordinator = mock(SandboxCoordinator.class);
        EventPublisher events = mock(EventPublisher.class);
        runStore.clear();

        UUID instanceId = UUID.randomUUID();
        UUID releaseId = UUID.randomUUID();
        instance = new TaskInstanceEntity(instanceId, TENANT, USER, releaseId, "RUNNING", null);
        step1 = new StepInstanceEntity(UUID.randomUUID(), TENANT, instanceId, "step-one", "AVAILABLE");

        TaskYamlLoader loader = new TaskYamlLoader();
        String definitionJson = new ObjectMapper()
                .writeValueAsString(loader.readTree(FINAL_CHECK_YAML));
        TaskReleaseEntity release = new TaskReleaseEntity(
                releaseId, TENANT, UUID.randomUUID(), "1.0.0", "simulator.dev/v1alpha1", "digest", definitionJson);

        when(instances.findById(instanceId)).thenAnswer(inv -> Optional.of(instance));
        when(steps.findByTaskInstanceIdAndStepKey(instanceId, "step-one")).thenReturn(Optional.of(step1));
        when(steps.findByTaskInstanceId(instanceId)).thenAnswer(inv -> List.of(step1));
        when(steps.findById(step1.getId())).thenReturn(Optional.of(step1));
        when(releases.findById(releaseId)).thenReturn(Optional.of(release));
        when(executions.save(any())).thenAnswer(inv -> inv.getArgument(0));

        when(runs.saveAndFlush(any())).thenAnswer(inv -> {
            CheckRunEntity run = inv.getArgument(0);
            runStore.put(run.getId(), run);
            return run;
        });
        when(runs.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(runs.findById(any())).thenAnswer(inv -> Optional.ofNullable(runStore.get(inv.getArgument(0))));
        when(runs.findByTaskInstanceIdAndCommandId(any(), any())).thenAnswer(inv ->
                runStore.values().stream()
                        .filter(r -> r.getTaskInstanceId().equals(inv.getArgument(0))
                                && Objects.equals(r.getCommandId(), inv.getArgument(1)))
                        .findFirst());

        // 步骤 check（bash）始终通过；finalChecks（finalsentry）由 finalCheckTargetReady 决定
        SandboxExecutor executor = (argv, timeout, maxBytes) -> {
            String command = argv.get(argv.size() - 1);
            boolean found = command.equals("bash") || (command.equals("finalsentry") && finalCheckTargetReady.get());
            return new SandboxExecutor.ExecResult(
                    found ? 0 : 1, found ? "/usr/bin/x" : "", "not found", false, Duration.ofMillis(3));
        };
        when(coordinator.executorFor(instanceId)).thenReturn(executor);

        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));

        ObjectMapper mapper = new ObjectMapper();
        var tenantService = mock(com.example.devsim.tenant.application.TenantService.class);
        when(tenantService.platformTenantId()).thenReturn(TENANT);
        TaskCatalogService catalog = new TaskCatalogService(releases, loader, tenantService);
        ValidationPlanCompiler compiler = new ValidationPlanCompiler("120s");
        ValidationExecutor validationExecutor = new NativeCheckerExecutor(
                new CheckerRegistry(List.of(new CommandExistsChecker())), new AssertionEngine());
        StepCompletionService completion = new StepCompletionService(steps, events);
        var activity = mock(com.example.devsim.runtime.application.activity.ActivityRecorder.class);
        CheckResultPersister persister = new CheckResultPersister(
                runs, executions, evidence, steps, completion, events, activity, mapper);
        CheckCommandService commandService = new CheckCommandService(
                instances, steps, runs, releases, catalog, compiler, events, activity, mapper);
        FinalCheckService finalCheckService = new FinalCheckService(
                instances, steps, runs, releases, catalog, compiler, validationExecutor, persister,
                completion, coordinator, events, activity, txManager);
        engine = new CheckEngine(commandService, persister, finalCheckService, validationExecutor,
                coordinator, instances, steps, executions, evidence);
    }

    @Test
    void failedFinalCheckBouncesLastRequiredStepBackToInProgress() {
        var outcome = engine.runStepChecks(instanceId(), "step-one", null, USER);

        // 步骤本体通过，但 finalChecks 未过 → 步骤退回、实例保持 RUNNING
        assertThat(outcome.stepStatus()).isEqualTo("PASSED");
        assertThat(outcome.taskStatus()).isEqualTo("RUNNING");
        assertThat(step1.getStatus()).isEqualTo("IN_PROGRESS");
        assertThat(instance.getStatus()).isEqualTo("RUNNING");
        assertThat(instance.getCompletedAt()).isNull();
        // final run 是 SYSTEM 触发、stepInstanceId=null 的独立 CheckRun，终态 FAILED
        assertThat(runStore.values())
                .anySatisfy(r -> {
                    assertThat(r.getTriggerType()).isEqualTo("SYSTEM");
                    assertThat(r.getStepInstanceId()).isNull();
                    assertThat(r.getStatus()).isEqualTo("FAILED");
                });
    }

    @Test
    void retriedStepWithFixedEnvironmentCompletesTask() {
        engine.runStepChecks(instanceId(), "step-one", null, USER); // finalChecks 失败 → 回退
        assertThat(step1.getStatus()).isEqualTo("IN_PROGRESS");

        finalCheckTargetReady.set(true); // 学员修复环境后重跑同一步骤
        var retry = engine.runStepChecks(instanceId(), "step-one", null, USER);

        assertThat(retry.stepStatus()).isEqualTo("PASSED");
        assertThat(retry.taskStatus()).isEqualTo("COMPLETED");
        assertThat(instance.getStatus()).isEqualTo("COMPLETED");
        assertThat(instance.getCompletedAt()).isNotNull();
    }

    private UUID instanceId() {
        return instance.getId();
    }
}
