package com.example.devsim.runtime.application;

import com.example.devsim.checker.domain.AssertionEngine;
import com.example.devsim.checker.domain.CheckerRegistry;
import com.example.devsim.checker.infrastructure.CommandExistsChecker;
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
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * finalChecks 闭环（CR P1-1）：所有必做步骤 PASSED 后 finalChecks 未过时，
 * 最后一个必做步骤必须退回 IN_PROGRESS（学员可修复环境后重跑该步骤再次触发
 * finalChecks），实例保持 RUNNING——否则实例永远卡死在"步骤全过但未完成"。
 */
class CheckEngineFinalChecksTest {

    private static final String USER = "student-1";

    private CheckEngine engine;
    private TaskInstanceEntity instance;
    private StepInstanceEntity step1;
    /** 模拟"学员修复环境"：置 true 后 finalChecks 的目标命令变为可用。 */
    private final AtomicBoolean finalCheckTargetReady = new AtomicBoolean(false);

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
        EvidenceRepository evidence = mock(EvidenceRepository.class);
        TaskReleaseRepository releases = mock(TaskReleaseRepository.class);
        SandboxCoordinator coordinator = mock(SandboxCoordinator.class);
        EventPublisher events = mock(EventPublisher.class);

        UUID instanceId = UUID.randomUUID();
        UUID releaseId = UUID.randomUUID();
        instance = new TaskInstanceEntity(instanceId, USER, releaseId, "RUNNING", null);
        step1 = new StepInstanceEntity(UUID.randomUUID(), instanceId, "step-one", "AVAILABLE");

        TaskYamlLoader loader = new TaskYamlLoader();
        String definitionJson = new ObjectMapper()
                .writeValueAsString(loader.readTree(FINAL_CHECK_YAML));
        TaskReleaseEntity release = new TaskReleaseEntity(
                releaseId, UUID.randomUUID(), "1.0.0", "simulator.dev/v1alpha1", "digest", definitionJson);

        when(instances.findById(instanceId)).thenReturn(Optional.of(instance));
        when(steps.findByTaskInstanceIdAndStepKey(instanceId, "step-one")).thenReturn(Optional.of(step1));
        when(steps.findByTaskInstanceId(instanceId)).thenAnswer(inv -> List.of(step1));
        when(releases.findById(releaseId)).thenReturn(Optional.of(release));
        when(executions.save(any())).thenAnswer(inv -> inv.getArgument(0));

        // 步骤 check（bash）始终通过；finalChecks（finalsentry）由 finalCheckTargetReady 决定
        SandboxExecutor executor = (argv, timeout, maxBytes) -> {
            String command = argv.get(argv.size() - 1);
            boolean found = command.equals("bash") || (command.equals("finalsentry") && finalCheckTargetReady.get());
            return new SandboxExecutor.ExecResult(
                    found ? 0 : 1, found ? "/usr/bin/x" : "", "not found", false, Duration.ofMillis(3));
        };
        when(coordinator.executorFor(instanceId)).thenReturn(executor);

        TaskCatalogService catalog = new TaskCatalogService(releases, loader);
        engine = new CheckEngine(
                new CheckerRegistry(List.of(new CommandExistsChecker())),
                new AssertionEngine(), instances, steps, executions, evidence,
                releases, catalog, coordinator, events, new ObjectMapper(), "120s");
    }

    @Test
    void failedFinalCheckBouncesLastRequiredStepBackToInProgress() {
        var outcome = engine.runStepChecks(instanceId(), "step-one", null, USER);

        // 步骤本体通过，但 finalChecks 未过 → 步骤退回、实例保持 RUNNING
        assertThat(outcome.stepStatus()).isEqualTo("PASSED");
        assertThat(step1.getStatus()).isEqualTo("IN_PROGRESS");
        assertThat(instance.getStatus()).isEqualTo("RUNNING");
        assertThat(instance.getCompletedAt()).isNull();
    }

    @Test
    void retriedStepWithFixedEnvironmentCompletesTask() {
        engine.runStepChecks(instanceId(), "step-one", null, USER); // finalChecks 失败 → 回退
        assertThat(step1.getStatus()).isEqualTo("IN_PROGRESS");

        finalCheckTargetReady.set(true); // 学员修复环境后重跑同一步骤
        var retry = engine.runStepChecks(instanceId(), "step-one", null, USER);

        assertThat(retry.stepStatus()).isEqualTo("PASSED");
        assertThat(instance.getStatus()).isEqualTo("COMPLETED");
        assertThat(instance.getCompletedAt()).isNotNull();
    }

    private UUID instanceId() {
        return instance.getId();
    }
}
