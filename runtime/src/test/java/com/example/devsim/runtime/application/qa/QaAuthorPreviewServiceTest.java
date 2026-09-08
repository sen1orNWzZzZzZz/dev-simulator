package com.example.devsim.runtime.application.qa;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.application.TaskCatalogService;
import com.example.devsim.task.domain.AssistancePolicy;
import com.example.devsim.task.domain.CompletionPolicy;
import com.example.devsim.task.domain.ConditionNode;
import com.example.devsim.task.domain.CheckDefinition;
import com.example.devsim.task.domain.StepDefinition;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.task.domain.TaskMetadata;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 作者预览（ADR-002 P4）：定义侧模拟——attempts 递进驱动阶梯、判定理由链透出、
 * 越级内容计数、stepKey 过滤与未知步骤 400、未知 release 404。
 */
class QaAuthorPreviewServiceTest {

    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private TaskReleaseRepository releases;
    private TaskCatalogService catalog;
    private QaAuthorPreviewService service;

    private UUID releaseId;
    private TaskReleaseEntity release;

    @BeforeEach
    void setUp() {
        releases = mock(TaskReleaseRepository.class);
        catalog = mock(TaskCatalogService.class);
        service = new QaAuthorPreviewService(releases, catalog, new QaPolicyService("", false));

        releaseId = UUID.randomUUID();
        release = new TaskReleaseEntity(releaseId, TENANT, UUID.randomUUID(), "1.0.0",
                "simulator.dev/v1alpha1", "digest-preview", "{}");
        when(releases.findById(releaseId)).thenReturn(Optional.of(release));
        when(catalog.loadDefinition(any())).thenReturn(definition());
    }

    private static TaskDefinition definition() {
        StepDefinition step = new StepDefinition("install", "安装", "目标", "说明",
                null, null, null,
                new ConditionNode.Run(new CheckDefinition("c1", "command.exists", 1,
                        null, null, null, Map.of("command", "ls"), null, null)),
                null,
                List.of(
                        new StepDefinition.Hint("h-c", null, "conceptual", "概念提示"),
                        new StepDefinition.Hint("h-d",
                                new StepDefinition.Hint.HintWhen(1, null), "diagnostic", "诊断提示"),
                        new StepDefinition.Hint("h-s",
                                new StepDefinition.Hint.HintWhen(6, null), "solution", "解法内容")),
                null);
        AssistancePolicy assistance = new AssistancePolicy(new AssistancePolicy.AgentPolicy(
                true, "guided", null, null,
                new AssistancePolicy.AgentPolicy.Behavior("progressive-hints", false, null, 6)));
        return new TaskDefinition("simulator.dev/v1alpha1", "Task",
                new TaskMetadata("t", "1.0.0", "标题", null, null, null, null),
                null, null, null, List.of(step),
                new CompletionPolicy(List.of("install"), null), assistance, null);
    }

    @Test
    @SuppressWarnings("unchecked")
    void attemptsDriveLadderProgression() {
        Map<String, Object> zero = service.preview(releaseId, null, 0);
        Map<String, Object> step0 = ((List<Map<String, Object>>) zero.get("steps")).get(0);
        assertThat(step0.get("effectiveMaxLevel")).isEqualTo("diagnostic");
        assertThat((List<?>) step0.get("eligibleHints")).hasSize(1); // 仅无门槛的 conceptual
        assertThat(step0.get("withheldHintCount")).isEqualTo(2);

        Map<String, Object> six = service.preview(releaseId, null, 6);
        Map<String, Object> step6 = ((List<Map<String, Object>>) six.get("steps")).get(0);
        // 平台封顶 diagnostic：attempts=6 也只能多解锁 diagnostic hint；solution 被门挡住
        assertThat((List<?>) step6.get("eligibleHints")).hasSize(2);
        assertThat(step6.get("withheldHintCount")).isEqualTo(1);
        assertThat((List<String>) step6.get("reasons"))
                .anySatisfy(r -> assertThat(r).startsWith("solution-gate:blocked"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void stepKeyFiltersAndUnknownStepRejected() {
        Map<String, Object> one = service.preview(releaseId, "install", 0);
        assertThat((List<?>) one.get("steps")).hasSize(1);

        assertThatThrownBy(() -> service.preview(releaseId, "nope", 0))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code()).isEqualTo("QA_STEP_UNKNOWN");
    }

    @Test
    void unknownReleaseIs404() {
        assertThatThrownBy(() -> service.preview(UUID.randomUUID(), null, 0))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code()).isEqualTo("TASK_STATE_NOT_FOUND");
    }
}
