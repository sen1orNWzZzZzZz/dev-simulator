package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.infrastructure.CheckExecutionEntity;
import com.example.devsim.runtime.infrastructure.CheckExecutionRepository;
import com.example.devsim.runtime.infrastructure.QaSessionEntity;
import com.example.devsim.runtime.infrastructure.StepInstanceEntity;
import com.example.devsim.runtime.infrastructure.StepInstanceRepository;
import com.example.devsim.runtime.infrastructure.TaskActivityEventEntity;
import com.example.devsim.runtime.infrastructure.TaskActivityEventRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.application.TaskCatalogService;
import com.example.devsim.task.application.TaskYamlLoader;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Limit;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** QaContextSnapshotBuilder：步骤选择优先级、活动窗口截断、快照 hash 确定性（ADR-002 D6/D8）。 */
class QaContextSnapshotBuilderTest {

    private static final String USER = "student-1";

    private static final String TWO_STEP_YAML = """
            apiVersion: simulator.dev/v1alpha1
            kind: Task
            metadata: { id: two-step, version: 1.0.0, title: Two Steps }
            learning:
              objectives: [验证快照构建]
            environment:
              sandbox: { image: simulator/java-dev:21 }
            steps:
              - id: step-one
                title: Step One
                objective: 第一个目标
                instructions: noop
                completion:
                  all:
                    - check: { id: c1, type: command.exists, params: { command: bash } }
              - id: step-two
                title: Step Two
                objective: 第二个目标
                instructions: noop
                completion:
                  all:
                    - check: { id: c2, type: command.exists, params: { command: sh } }
            completion:
              requiredSteps: [step-one, step-two]
            """;

    private final ObjectMapper mapper = new ObjectMapper();

    private StepInstanceRepository steps;
    private CheckExecutionRepository checkExecutions;
    private TaskActivityEventRepository activityEvents;
    private QaContextSnapshotBuilder builder;

    private UUID instanceId;
    private TaskInstanceEntity instance;
    private QaSessionEntity session;
    private StepInstanceEntity stepOne;
    private StepInstanceEntity stepTwo;

    @BeforeEach
    void setUp() throws Exception {
        steps = mock(StepInstanceRepository.class);
        checkExecutions = mock(CheckExecutionRepository.class);
        activityEvents = mock(TaskActivityEventRepository.class);
        TaskReleaseRepository releases = mock(TaskReleaseRepository.class);

        instanceId = UUID.randomUUID();
        UUID releaseId = UUID.randomUUID();
        instance = new TaskInstanceEntity(instanceId, USER, releaseId, "RUNNING", null);
        session = new QaSessionEntity(UUID.randomUUID(), USER, instanceId, releaseId,
                "digest-1", UUID.randomUUID(), QaPolicy.VERSION);
        stepOne = new StepInstanceEntity(UUID.randomUUID(), instanceId, "step-one", "AVAILABLE");
        stepTwo = new StepInstanceEntity(UUID.randomUUID(), instanceId, "step-two", "LOCKED");

        TaskYamlLoader loader = new TaskYamlLoader();
        String definitionJson = mapper.writeValueAsString(loader.readTree(TWO_STEP_YAML));
        TaskReleaseEntity release = new TaskReleaseEntity(
                releaseId, UUID.randomUUID(), "1.0.0", "simulator.dev/v1alpha1", "digest-1", definitionJson);

        when(releases.findById(releaseId)).thenReturn(Optional.of(release));
        when(steps.findByTaskInstanceId(instanceId)).thenReturn(List.of(stepOne, stepTwo));
        when(steps.findByTaskInstanceIdAndStepKey(instanceId, "step-one")).thenReturn(Optional.of(stepOne));
        when(steps.findByTaskInstanceIdAndStepKey(instanceId, "step-two")).thenReturn(Optional.of(stepTwo));
        when(checkExecutions.findByTaskInstanceIdOrderByStartedAtDesc(instanceId)).thenReturn(List.of());
        when(activityEvents.findByTaskInstanceIdAndCursorGreaterThanOrderByCursorAsc(
                eq(instanceId), anyLong(), any(Limit.class))).thenReturn(List.of());

        builder = new QaContextSnapshotBuilder(
                new QaContextReadService(steps, checkExecutions, activityEvents, mapper),
                releases, new TaskCatalogService(releases, loader), mapper);
    }

    @Test
    void explicitStepWinsAndUnknownStepRejected() throws Exception {
        var snapshot = builder.build(instance, session, "step-two");

        JsonNode node = mapper.readTree(snapshot.json());
        assertThat(node.path("currentStep").path("stepKey").asText()).isEqualTo("step-two");
        assertThat(node.path("currentStep").path("selectionSource").asText()).isEqualTo("EXPLICIT");
        assertThat(snapshot.currentStepKey()).isEqualTo("step-two");

        assertThatThrownBy(() -> builder.build(instance, session, "nope"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code()).isEqualTo("QA_STEP_UNKNOWN");
    }

    @Test
    void activeStepPreferredOverAvailable() throws Exception {
        stepOne.setStatus("IN_PROGRESS");

        var snapshot = builder.build(instance, session, null);

        JsonNode node = mapper.readTree(snapshot.json());
        assertThat(node.path("currentStep").path("stepKey").asText()).isEqualTo("step-one");
        assertThat(node.path("currentStep").path("selectionSource").asText()).isEqualTo("ACTIVE");
        assertThat(node.path("currentStep").path("objective").asText()).isEqualTo("第一个目标");
        assertThat(node.path("task").path("title").asText()).isEqualTo("Two Steps");
        assertThat(node.path("task").path("digest").asText()).isEqualTo("digest-1");
        assertThat(node.path("policy").path("maxHintLevel").asText()).isEqualTo("diagnostic");
        assertThat(node.path("specVersion").asText()).isEqualTo(QaContextSnapshotBuilder.SPEC_VERSION);
    }

    @Test
    void availableSelectedWhenNoActive() throws Exception {
        stepOne.markPassed(); // step-two AVAILABLE → 选 step-two
        stepTwo.setStatus("AVAILABLE");

        var snapshot = builder.build(instance, session, null);

        JsonNode node = mapper.readTree(snapshot.json());
        assertThat(node.path("currentStep").path("stepKey").asText()).isEqualTo("step-two");
        assertThat(node.path("currentStep").path("selectionSource").asText()).isEqualTo("AVAILABLE");
    }

    @Test
    void lastFailedInferredWhenNothingActiveOrAvailable() throws Exception {
        stepOne.setStatus("BLOCKED");
        stepTwo.markPassed();
        CheckExecutionEntity failed = new CheckExecutionEntity(UUID.randomUUID(), UUID.randomUUID(),
                instanceId, stepOne.getId(), "c1", "MANUAL", "FAILED", "cmd-1");
        failed.finish("FAILED", "bash 未找到", null, null, null, 12);
        when(checkExecutions.findByTaskInstanceIdOrderByStartedAtDesc(instanceId))
                .thenReturn(List.of(failed));

        var snapshot = builder.build(instance, session, null);

        JsonNode node = mapper.readTree(snapshot.json());
        assertThat(node.path("currentStep").path("stepKey").asText()).isEqualTo("step-one");
        assertThat(node.path("currentStep").path("selectionSource").asText()).isEqualTo("LAST_FAILED");
        // recentChecks：只用 status+summary 行字段
        JsonNode check = node.path("recentChecks").get(0);
        assertThat(check.path("checkKey").asText()).isEqualTo("c1");
        assertThat(check.path("summary").asText()).isEqualTo("bash 未找到");
        assertThat(snapshot.latestCheckSummary()).isEqualTo("bash 未找到");
    }

    @Test
    void noStepSelectedWhenAllPassed() throws Exception {
        stepOne.markPassed();
        stepTwo.markPassed();

        var snapshot = builder.build(instance, session, null);

        assertThat(snapshot.currentStepKey()).isNull();
        assertThat(mapper.readTree(snapshot.json()).path("currentStep").isNull()).isTrue();
    }

    @Test
    void passedExplicitStepExposesNextStep() throws Exception {
        stepOne.markPassed();
        stepTwo.setStatus("AVAILABLE");

        var snapshot = builder.build(instance, session, "step-one");

        JsonNode node = mapper.readTree(snapshot.json());
        assertThat(node.path("nextStep").path("stepKey").asText()).isEqualTo("step-two");
        assertThat(node.path("nextStep").path("title").asText()).isEqualTo("Step Two");
    }

    @Test
    void activityWindowTruncatesAtFiftyAndHashIsDeterministic() throws Exception {
        List<TaskActivityEventEntity> fiftyOne = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            fiftyOne.add(new TaskActivityEventEntity(UUID.randomUUID(), instanceId, USER, null,
                    "terminal.command.started", "SHELL_HOOK", "UNTRUSTED", "evt-" + i,
                    "{\"command\":\"cmd" + i + "\"}", Instant.now()));
        }
        when(activityEvents.findByTaskInstanceIdAndCursorGreaterThanOrderByCursorAsc(
                eq(instanceId), anyLong(), any(Limit.class))).thenReturn(fiftyOne);

        var first = builder.build(instance, session, null);
        var second = builder.build(instance, session, null);

        assertThat(first.truncated()).isTrue();
        assertThat(first.activityCount()).isEqualTo(50);
        JsonNode node = mapper.readTree(first.json());
        assertThat(node.path("activity").path("events")).hasSize(50);
        assertThat(node.path("activity").path("truncated").asBoolean()).isTrue();
        // 确定性：同输入两次构建 hash 相等（D8 审计前提）
        assertThat(first.json()).isEqualTo(second.json());
        assertThat(first.sha256()).isEqualTo(second.sha256()).hasSize(64);
    }
}
