package com.example.devsim.runtime.application;

import com.example.devsim.checker.domain.AssertionEngine;
import com.example.devsim.checker.domain.CheckerRegistry;
import com.example.devsim.checker.infrastructure.CommandExistsChecker;
import com.example.devsim.runtime.infrastructure.CheckExecutionEntity;
import com.example.devsim.runtime.infrastructure.CheckExecutionRepository;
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

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * CheckEngine 组件测试：stub SandboxExecutor + mock 仓储，验证步骤推进、
 * 解锁、任务完成汇总、幂等重放与 FAILED/ERROR 语义（docs §8.1）。
 */
class CheckEngineTest {

    private static final String USER = "student-1";

    private TaskInstanceRepository instances;
    private StepInstanceRepository steps;
    private CheckExecutionRepository executions;
    private SandboxCoordinator coordinator;
    private CheckEngine engine;

    private UUID instanceId;
    private TaskInstanceEntity instance;
    private StepInstanceEntity step1;
    private StepInstanceEntity step2;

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
        EvidenceRepository evidence = mock(EvidenceRepository.class);
        TaskReleaseRepository releases = mock(TaskReleaseRepository.class);
        coordinator = mock(SandboxCoordinator.class);
        EventPublisher events = mock(EventPublisher.class);

        instanceId = UUID.randomUUID();
        UUID releaseId = UUID.randomUUID();
        instance = new TaskInstanceEntity(instanceId, USER, releaseId, "RUNNING", null);
        step1 = new StepInstanceEntity(UUID.randomUUID(), instanceId, "step-one", "AVAILABLE");
        step2 = new StepInstanceEntity(UUID.randomUUID(), instanceId, "step-two", "LOCKED");

        TaskYamlLoader loader = new TaskYamlLoader();
        String definitionJson = new ObjectMapper()
                .writeValueAsString(loader.readTree(TWO_STEP_YAML));
        TaskReleaseEntity release = new TaskReleaseEntity(
                releaseId, UUID.randomUUID(), "1.0.0", "simulator.dev/v1alpha1", "digest", definitionJson);

        when(instances.findById(instanceId)).thenReturn(Optional.of(instance));
        when(steps.findByTaskInstanceIdAndStepKey(instanceId, "step-one")).thenReturn(Optional.of(step1));
        when(steps.findByTaskInstanceIdAndStepKey(instanceId, "step-two")).thenReturn(Optional.of(step2));
        when(steps.findByTaskInstanceId(instanceId)).thenAnswer(inv -> List.of(step1, step2));
        when(releases.findById(releaseId)).thenReturn(Optional.of(release));
        when(executions.save(any())).thenAnswer(inv -> inv.getArgument(0));

        TaskCatalogService catalog = new TaskCatalogService(releases, loader);
        engine = new CheckEngine(
                new CheckerRegistry(List.of(new CommandExistsChecker())),
                new AssertionEngine(), instances, steps, executions, evidence,
                releases, catalog, coordinator, events, new ObjectMapper());
    }

    @Test
    void failedCheckMovesStepBackToInProgress() {
        setUpExecutor(1);
        var outcome = engine.runStepChecks(instanceId, "step-one", "cmd-1", USER);
        assertThat(outcome.stepStatus()).isEqualTo("IN_PROGRESS");
        assertThat(outcome.results()).hasSize(1);
        assertThat(outcome.results().get(0).status()).isEqualTo("FAILED");
        assertThat(step1.getAttemptCount()).isEqualTo(1);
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
        engine.runStepChecks(instanceId, "step-two", null, USER);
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
    void commandIdReplaysOriginalExecution() {
        CheckExecutionEntity prior = new CheckExecutionEntity(
                UUID.randomUUID(), instanceId, step1.getId(), "c1", "MANUAL", "PASSED", "cmd-dup");
        prior.finish("PASSED", "done", null, "\"ok\"", null, 5);
        when(executions.findByTaskInstanceIdAndCommandIdOrderByStartedAtAsc(instanceId, "cmd-dup"))
                .thenReturn(List.of(prior));

        var outcome = engine.runStepChecks(instanceId, "step-one", "cmd-dup", USER);
        assertThat(outcome.replayed()).isTrue();
        assertThat(outcome.results().get(0).status()).isEqualTo("PASSED");
        assertThat(step1.getAttemptCount()).isEqualTo(0); // 重放不计新尝试
    }

    @Test
    void commandIdReplayReturnsAllChecksOfTheTrigger() {
        // 一次触发多个 check（共享 commandId）时，重放必须返回全部结果而非单行
        CheckExecutionEntity first = new CheckExecutionEntity(
                UUID.randomUUID(), instanceId, step1.getId(), "c1", "MANUAL", "PASSED", "cmd-multi");
        first.finish("PASSED", "done", null, "\"ok\"", null, 5);
        CheckExecutionEntity second = new CheckExecutionEntity(
                UUID.randomUUID(), instanceId, step1.getId(), "c2", "MANUAL", "FAILED", "cmd-multi");
        second.finish("FAILED", "missing", null, "\"\"", null, 3);
        when(executions.findByTaskInstanceIdAndCommandIdOrderByStartedAtAsc(instanceId, "cmd-multi"))
                .thenReturn(List.of(first, second));

        var outcome = engine.runStepChecks(instanceId, "step-one", "cmd-multi", USER);
        assertThat(outcome.replayed()).isTrue();
        assertThat(outcome.results()).hasSize(2);
        assertThat(outcome.results().get(1).status()).isEqualTo("FAILED");
    }
}
