package com.example.devsim.runtime.application.checks;

import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.runtime.infrastructure.CheckExecutionEntity;
import com.example.devsim.runtime.infrastructure.CheckExecutionRepository;
import com.example.devsim.runtime.infrastructure.CheckRunEntity;
import com.example.devsim.runtime.infrastructure.CheckRunRepository;
import com.example.devsim.runtime.infrastructure.EvidenceEntity;
import com.example.devsim.runtime.infrastructure.EvidenceRepository;
import com.example.devsim.runtime.infrastructure.StepInstanceEntity;
import com.example.devsim.runtime.infrastructure.StepInstanceRepository;
import com.example.devsim.shared.events.EventPublisher;
import com.example.devsim.task.application.TaskYamlLoader;
import com.example.devsim.task.domain.TaskDefinition;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** CheckResultPersister（TX-B）：重载锁 run、落 execution+evidence、终态聚合、步骤推进。 */
class CheckResultPersisterTest {

    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private CheckRunRepository runs;
    private CheckExecutionRepository executions;
    private EvidenceRepository evidence;
    private StepInstanceRepository steps;
    private CheckResultPersister persister;

    private UUID instanceId;
    private StepInstanceEntity step1;
    private CheckRunEntity run;
    private TaskDefinition definition;

    private static final String ONE_STEP_YAML = """
            apiVersion: simulator.dev/v1alpha1
            kind: Task
            metadata: { id: one-step, version: 1.0.0, title: One Step }
            learning:
              objectives: [验证 TX-B]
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
        runs = mock(CheckRunRepository.class);
        executions = mock(CheckExecutionRepository.class);
        evidence = mock(EvidenceRepository.class);
        steps = mock(StepInstanceRepository.class);
        EventPublisher events = mock(EventPublisher.class);

        instanceId = UUID.randomUUID();
        step1 = new StepInstanceEntity(UUID.randomUUID(), TENANT, instanceId, "step-one", "CHECKING");
        run = new CheckRunEntity(UUID.randomUUID(), TENANT, instanceId, step1.getId(), "MANUAL", "QUEUED", "cmd-1");
        run.markRunning();

        definition = new ObjectMapper().readerFor(TaskDefinition.class).readValue(
                new ObjectMapper().writeValueAsString(new TaskYamlLoader().readTree(ONE_STEP_YAML)));

        when(runs.findById(run.getId())).thenReturn(Optional.of(run));
        when(steps.findById(step1.getId())).thenReturn(Optional.of(step1));
        when(steps.findByTaskInstanceId(instanceId)).thenAnswer(inv -> List.of(step1));
        when(executions.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));

        StepCompletionService completion = new StepCompletionService(steps, events);
        persister = new CheckResultPersister(runs, executions, evidence, steps, completion,
                events,
                mock(com.example.devsim.runtime.application.activity.ActivityRecorder.class),
                new ObjectMapper());
    }

    @Test
    void persistsExecutionLinkedToRunWithEvidence() {
        CheckResult result = CheckResult.passed("ok", "/usr/bin/bash")
                .withEvidence(List.of(new com.example.devsim.checker.domain.Evidence(
                        "command-output", "out", java.util.Map.of("stdout", "/usr/bin/bash"),
                        com.example.devsim.checker.domain.Evidence.Sensitivity.PUBLIC, false)));

        var outcome = persister.persist(run.getId(), definition,
                List.of(new ValidationExecutor.ExecutedValidation("c1", result)), "student-1");

        ArgumentCaptor<CheckExecutionEntity> rowCaptor = ArgumentCaptor.forClass(CheckExecutionEntity.class);
        verify(executions).saveAndFlush(rowCaptor.capture());
        CheckExecutionEntity row = rowCaptor.getValue();
        assertThat(row.getCheckRunId()).isEqualTo(run.getId()); // 子记录挂到 run
        assertThat(row.getTaskInstanceId()).isEqualTo(instanceId);
        assertThat(row.getStepInstanceId()).isEqualTo(step1.getId());
        assertThat(row.getCommandId()).isEqualTo("cmd-1");
        assertThat(row.getStatus()).isEqualTo("PASSED");
        assertThat(row.getActualJson()).isEqualTo("\"/usr/bin/bash\"");
        verify(evidence).save(any(EvidenceEntity.class));
        assertThat(run.getStatus()).isEqualTo("PASSED"); // 终态聚合
        assertThat(outcome.stepStatusAfter()).isEqualTo("PASSED");
        assertThat(outcome.allRequiredPassed()).isTrue();
    }

    @Test
    void failedResultBouncesStepAndAggregatesRunVerdict() {
        CheckResult failed = CheckResult.failed("missing", "bash", "", List.of());

        var outcome = persister.persist(run.getId(), definition,
                List.of(new ValidationExecutor.ExecutedValidation("c1", failed)), "student-1");

        assertThat(run.getStatus()).isEqualTo("FAILED");
        assertThat(step1.getStatus()).isEqualTo("IN_PROGRESS");
        assertThat(outcome.stepStatusAfter()).isEqualTo("IN_PROGRESS");
        assertThat(outcome.allRequiredPassed()).isFalse();
    }

    @Test
    void mixedFailureAndTimeoutAggregatesToFailed() {
        // 有 FAILED 优先归学员（TIMEOUT 不吞掉学员失败）；聚合规则与 V4 回填一致
        var outcome = persister.persist(run.getId(), definition, List.of(
                new ValidationExecutor.ExecutedValidation("c1", CheckResult.timeout("t", List.of())),
                new ValidationExecutor.ExecutedValidation("c1", CheckResult.failed("f", null, null, List.of()))),
                "student-1");
        assertThat(run.getStatus()).isEqualTo("FAILED");
        assertThat(outcome.executions()).hasSize(2);
    }

    // ---------- BE-002：failedAttemptCount 只计终态 FAILED ----------

    @Test
    void failedVerdictIncrementsFailedAttemptCount() {
        persister.persist(run.getId(), definition, List.of(
                new ValidationExecutor.ExecutedValidation("c1",
                        CheckResult.failed("missing", "bash", "", List.of()))),
                "student-1");
        assertThat(step1.getFailedAttemptCount()).isEqualTo(1);
    }

    @Test
    void passedVerdictDoesNotIncrementFailedAttemptCount() {
        persister.persist(run.getId(), definition, List.of(
                new ValidationExecutor.ExecutedValidation("c1", CheckResult.passed("ok", "x"))),
                "student-1");
        assertThat(run.getStatus()).isEqualTo("PASSED");
        assertThat(step1.getFailedAttemptCount()).isZero();
    }

    @Test
    void errorVerdictDoesNotIncrementFailedAttemptCount() {
        // 基础设施故障不是学员失败：不得解锁 failedAttemptsGte 提示/solution
        persister.persist(run.getId(), definition, List.of(
                new ValidationExecutor.ExecutedValidation("c1",
                        CheckResult.error("sandbox unreachable", List.of()))),
                "student-1");
        assertThat(run.getStatus()).isEqualTo("ERROR");
        assertThat(step1.getFailedAttemptCount()).isZero();
    }

    @Test
    void timeoutOnlyVerdictDoesNotIncrementFailedAttemptCount() {
        persister.persist(run.getId(), definition, List.of(
                new ValidationExecutor.ExecutedValidation("c1",
                        CheckResult.timeout("check timed out", List.of()))),
                "student-1");
        assertThat(run.getStatus()).isEqualTo("TIMEOUT");
        assertThat(step1.getFailedAttemptCount()).isZero();
    }
}
