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
import com.example.devsim.runtime.infrastructure.CheckExecutionEntity;
import com.example.devsim.runtime.infrastructure.CheckExecutionRepository;
import com.example.devsim.runtime.infrastructure.CheckRunEntity;
import com.example.devsim.runtime.infrastructure.CheckRunRepository;
import com.example.devsim.runtime.infrastructure.EvidenceEntity;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * CheckEngine 门面 + checks 编排模块的组件测试：stub SandboxExecutor + mock 仓储
 * （CheckRun/execution 用内存存储模拟），验证步骤推进、解锁、任务完成汇总、
 * run 粒度幂等重放与 FAILED/ERROR/TIMEOUT 语义（docs §8.1、ADR-001 D4/D6）。
 */
class CheckEngineTest {

    private static final String USER = "student-1";
    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private TaskInstanceRepository instances;
    private StepInstanceRepository steps;
    private CheckExecutionRepository executions;
    private CheckRunRepository runs;
    private EvidenceRepository evidence;
    private SandboxCoordinator coordinator;
    private CheckEngine engine;

    private UUID instanceId;
    private TaskInstanceEntity instance;
    private StepInstanceEntity step1;
    private StepInstanceEntity step2;

    /** 内存存储：模拟 CheckRun / check_execution 表（含 saveAndFlush 后的 findById 重载）。 */
    private final Map<UUID, CheckRunEntity> runStore = new HashMap<>();
    private final List<CheckExecutionEntity> executionStore = new ArrayList<>();

    private static final String TWO_STEP_YAML = """
            apiVersion: simulator.dev/v1alpha1
            kind: Task
            metadata: { id: two-step, version: 1.0.0, title: Two Step }
            learning:
              objectives: [验证步骤推进]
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
              - id: step-two
                title: Step Two
                objective: sh 可用
                instructions: noop
                dependsOn: [step-one]
                completion:
                  all:
                    - check: { id: c2, type: command.exists, params: { command: sh } }
            completion:
              requiredSteps: [step-one, step-two]
            """;

    /** 返回固定退出码的执行器桩。 */
    private static SandboxExecutor stubExecutor(int exitCode) {
        return (argv, timeout, maxBytes) -> new SandboxExecutor.ExecResult(
                exitCode, exitCode == 0 ? "/usr/bin/x" : "", "not found", false, Duration.ofMillis(3));
    }

    private void setUpExecutor(int exitCode) {
        when(coordinator.executorFor(instanceId)).thenReturn(stubExecutor(exitCode));
    }

    @BeforeEach
    void setUp() throws Exception {
        instances = mock(TaskInstanceRepository.class);
        steps = mock(StepInstanceRepository.class);
        executions = mock(CheckExecutionRepository.class);
        runs = mock(CheckRunRepository.class);
        evidence = mock(EvidenceRepository.class);
        TaskReleaseRepository releases = mock(TaskReleaseRepository.class);
        coordinator = mock(SandboxCoordinator.class);
        EventPublisher events = mock(EventPublisher.class);
        runStore.clear();
        executionStore.clear();

        instanceId = UUID.randomUUID();
        UUID releaseId = UUID.randomUUID();
        instance = new TaskInstanceEntity(instanceId, TENANT, USER, releaseId, "RUNNING", null);
        step1 = new StepInstanceEntity(UUID.randomUUID(), TENANT, instanceId, "step-one", "AVAILABLE");
        step2 = new StepInstanceEntity(UUID.randomUUID(), TENANT, instanceId, "step-two", "LOCKED");

        TaskYamlLoader loader = new TaskYamlLoader();
        String definitionJson = new ObjectMapper()
                .writeValueAsString(loader.readTree(TWO_STEP_YAML));
        TaskReleaseEntity release = new TaskReleaseEntity(
                releaseId, TENANT, UUID.randomUUID(), "1.0.0", "simulator.dev/v1alpha1", "digest", definitionJson);

        when(instances.findById(instanceId)).thenAnswer(inv -> Optional.of(instance));
        when(steps.findByTaskInstanceIdAndStepKey(instanceId, "step-one")).thenReturn(Optional.of(step1));
        when(steps.findByTaskInstanceIdAndStepKey(instanceId, "step-two")).thenReturn(Optional.of(step2));
        when(steps.findByTaskInstanceId(instanceId)).thenAnswer(inv -> List.of(step1, step2));
        when(steps.findById(step1.getId())).thenReturn(Optional.of(step1));
        when(steps.findById(step2.getId())).thenReturn(Optional.of(step2));
        when(releases.findById(releaseId)).thenReturn(Optional.of(release));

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

        when(executions.saveAndFlush(any())).thenAnswer(inv -> {
            CheckExecutionEntity row = inv.getArgument(0);
            executionStore.add(row);
            return row;
        });
        when(executions.findByCheckRunIdOrderByStartedAtAsc(any())).thenAnswer(inv ->
                executionStore.stream()
                        .filter(r -> Objects.equals(r.getCheckRunId(), inv.getArgument(0)))
                        .toList());

        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));

        ObjectMapper mapper = new ObjectMapper();
        var tenantService = mock(com.example.devsim.tenant.application.TenantService.class);
        when(tenantService.platformTenantId()).thenReturn(TENANT);
        TaskCatalogService catalog = new TaskCatalogService(releases, loader, tenantService);
        ValidationPlanCompiler compiler = new ValidationPlanCompiler("120s");
        ValidationExecutor executor = new NativeCheckerExecutor(
                new CheckerRegistry(List.of(new CommandExistsChecker())), new AssertionEngine());
        StepCompletionService completion = new StepCompletionService(steps, events);
        var activity = mock(com.example.devsim.runtime.application.activity.ActivityRecorder.class);
        CheckResultPersister persister = new CheckResultPersister(
                runs, executions, evidence, steps, completion, events, activity, mapper);
        CheckCommandService commandService = new CheckCommandService(
                instances, steps, runs, releases, catalog, compiler, events, activity, mapper);
        FinalCheckService finalCheckService = new FinalCheckService(
                instances, steps, runs, releases, catalog, compiler, executor, persister,
                completion, coordinator, events, activity, txManager);
        engine = new CheckEngine(commandService, persister, finalCheckService, executor,
                coordinator, instances, steps, executions, evidence);
    }

    @Test
    void failedCheckMovesStepBackToInProgress() {
        setUpExecutor(1);
        var outcome = engine.runStepChecks(instanceId, "step-one", "cmd-1", USER);
        assertThat(outcome.stepStatus()).isEqualTo("IN_PROGRESS");
        assertThat(outcome.results()).hasSize(1);
        assertThat(outcome.results().get(0).status()).isEqualTo("FAILED");
        assertThat(outcome.checkRunId()).isNotNull();
        assertThat(step1.getAttemptCount()).isEqualTo(1);
        // run 粒度终态：FAILED 归学员
        assertThat(runStore.values()).singleElement()
                .satisfies(r -> assertThat(r.getStatus()).isEqualTo("FAILED"));
    }

    @Test
    void passedCheckUnlocksDependentStep() {
        setUpExecutor(0);
        var outcome = engine.runStepChecks(instanceId, "step-one", null, USER);
        assertThat(outcome.stepStatus()).isEqualTo("PASSED");
        assertThat(step2.getStatus()).isEqualTo("AVAILABLE");
        assertThat(instance.getStatus()).isEqualTo("RUNNING"); // 还有 step-two 未过
    }

    @Test
    void allRequiredStepsPassCompletesTask() {
        setUpExecutor(0);
        engine.runStepChecks(instanceId, "step-one", null, USER);
        step2.setStatus("AVAILABLE");
        var second = engine.runStepChecks(instanceId, "step-two", null, USER);
        assertThat(second.taskStatus()).isEqualTo("COMPLETED");
        assertThat(instance.getStatus()).isEqualTo("COMPLETED");
        assertThat(instance.getCompletedAt()).isNotNull();
    }

    @Test
    void lockedStepIsRejectedWithConflict() {
        assertThatThrownBy(() -> engine.runStepChecks(instanceId, "step-two", null, USER))
                .isInstanceOf(com.example.devsim.shared.error.ApiException.class)
                .hasMessageContaining("LOCKED");
    }

    @Test
    void nonRunningInstanceIsRejectedWithConflict() {
        instance.transitionTo("PROVISIONING");
        assertThatThrownBy(() -> engine.runStepChecks(instanceId, "step-one", null, USER))
                .isInstanceOf(com.example.devsim.shared.error.ApiException.class);
    }

    @Test
    void commandIdReplaysOriginalRun() {
        setUpExecutor(0);
        var first = engine.runStepChecks(instanceId, "step-one", "cmd-dup", USER);

        var outcome = engine.runStepChecks(instanceId, "step-one", "cmd-dup", USER);
        assertThat(outcome.replayed()).isTrue();
        assertThat(outcome.checkRunId()).isEqualTo(first.checkRunId()); // 重放返回原 run
        assertThat(outcome.results().get(0).status()).isEqualTo("PASSED");
        assertThat(step1.getAttemptCount()).isEqualTo(1); // 重放不计新尝试
        assertThat(runStore).hasSize(1); // 不产生新 run
    }

    @Test
    void sameCommandIdWhileRunActiveConflicts() {
        // 活动 run（QUEUED/RUNNING）+ 同 commandId → 409（run 粒度并发守卫）
        CheckRunEntity active = new CheckRunEntity(
                UUID.randomUUID(), TENANT, instanceId, step1.getId(), "MANUAL", "RUNNING", "cmd-busy");
        runStore.put(active.getId(), active);

        assertThatThrownBy(() -> engine.runStepChecks(instanceId, "step-one", "cmd-busy", USER))
                .isInstanceOf(com.example.devsim.shared.error.ApiException.class)
                .hasMessageContaining("already running");
    }

    @Test
    void hardKillExitCodeMapsToTimeoutNotStudentFailure() {
        // 容器内 timeout 命令的 124/137 退出码 = 平台超时（TIMEOUT），不得记为学员 FAILED
        setUpExecutor(124);
        var outcome = engine.runStepChecks(instanceId, "step-one", "cmd-timeout", USER);
        assertThat(outcome.results().get(0).status()).isEqualTo("TIMEOUT");
        assertThat(outcome.stepStatus()).isEqualTo("IN_PROGRESS");
        assertThat(runStore.values()).singleElement()
                .satisfies(r -> assertThat(r.getStatus()).isEqualTo("TIMEOUT"));
    }

    @Test
    void executionExceptionMarksRunErrorAndReleasesStep() {
        // 崩溃着陆态保护（ADR-001 P1 interim）：执行/持久化抛错 → run 置 ERROR、
        // 步骤退回 IN_PROGRESS，不会被 uk_check_run_active_step 永久锁死。
        // 直接打爆 executor 装配路径模拟执行期异常。
        org.mockito.Mockito.doThrow(new IllegalStateException("coordinator down"))
                .when(coordinator).executorFor(instanceId);

        assertThatThrownBy(() -> engine.runStepChecks(instanceId, "step-one", "cmd-x", USER))
                .isInstanceOf(IllegalStateException.class);
        assertThat(runStore.values()).singleElement()
                .satisfies(r -> assertThat(r.getStatus()).isEqualTo("ERROR"));
        assertThat(step1.getStatus()).isEqualTo("IN_PROGRESS");

        // 步骤已放开：换 commandId 可以重新触发
        org.mockito.Mockito.doReturn(stubExecutor(0)).when(coordinator).executorFor(instanceId);
        var retry = engine.runStepChecks(instanceId, "step-one", "cmd-y", USER);
        assertThat(retry.stepStatus()).isEqualTo("PASSED");
    }

    @Test
    void getExecutionRejectsStrangerWithNotFound() {
        CheckExecutionEntity row = finishedRow("cmd-auth");
        when(executions.findById(row.getId())).thenReturn(Optional.of(row));

        // 不暴露存在性：对他人实例统一 404
        assertThatThrownBy(() -> engine.getExecution(row.getId(), "student-2", "STUDENT"))
                .isInstanceOf(com.example.devsim.shared.error.ApiException.class)
                .hasMessageContaining("not found");
    }

    @Test
    void getExecutionHidesNonPublicPayloadFromOwner() {
        CheckExecutionEntity row = finishedRow("cmd-owner");
        when(executions.findById(row.getId())).thenReturn(Optional.of(row));
        when(evidence.findByCheckExecutionId(row.getId())).thenReturn(List.of(
                new EvidenceEntity(UUID.randomUUID(), TENANT, row.getId(), "stdout", "out", "{\"v\":1}", "PUBLIC", false),
                new EvidenceEntity(UUID.randomUUID(), TENANT, row.getId(), "stdout", "secret", "{\"key\":1}",
                        "INTERNAL", false)));

        var detail = engine.getExecution(row.getId(), USER, "STUDENT");

        assertThat(detail.evidence()).hasSize(2);
        assertThat(detail.evidence().get(0).payloadJson()).isEqualTo("{\"v\":1}");
        assertThat(detail.evidence().get(1).payloadJson()).isNull(); // 敏感输出对属主也脱敏
    }

    @Test
    void getExecutionObserverSeesAllPayloads() {
        CheckExecutionEntity row = finishedRow("cmd-observer");
        when(executions.findById(row.getId())).thenReturn(Optional.of(row));
        when(evidence.findByCheckExecutionId(row.getId())).thenReturn(List.of(
                new EvidenceEntity(UUID.randomUUID(), TENANT, row.getId(), "stdout", "secret", "{\"key\":1}",
                        "INTERNAL", false)));

        var detail = engine.getExecution(row.getId(), "instructor-1", "INSTRUCTOR");

        assertThat(detail.evidence().get(0).payloadJson()).isEqualTo("{\"key\":1}");
    }

    private CheckExecutionEntity finishedRow(String commandId) {
        CheckExecutionEntity row = new CheckExecutionEntity(
                UUID.randomUUID(), TENANT, UUID.randomUUID(), instanceId, step1.getId(), "c1",
                "MANUAL", "PASSED", commandId);
        row.finish("PASSED", "done", null, "\"ok\"", null, 5);
        return row;
    }
}
