package com.example.devsim.task.application;

import com.example.devsim.checker.domain.CheckerRegistry;
import com.example.devsim.shared.error.ValidationIssue;
import com.example.devsim.task.domain.AssistancePolicy;
import com.example.devsim.task.domain.CompletionPolicy;
import com.example.devsim.task.domain.StepDefinition;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.task.domain.TaskMetadata;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * ADR-002 P4 YAML 收紧（TaskSemanticValidator.validateAgentBehavior）：
 * mayExecuteCommands=true 拒绝、direct 策略拒绝、solution hint 必须配揭示阈值。
 */
class TaskSemanticValidatorTest {

    private final CheckerRegistry checkers = mock(CheckerRegistry.class);
    private final TaskSemanticValidator validator = new TaskSemanticValidator(checkers);

    private TaskDefinition task(AssistancePolicy.AgentPolicy.Behavior behavior,
                                List<StepDefinition.Hint> hints) {
        when(checkers.exists(anyString(), anyInt())).thenReturn(true);
        StepDefinition step = new StepDefinition("s1", "步骤", "目标", "说明", null, null, null,
                new com.example.devsim.task.domain.ConditionNode.Run(
                        new com.example.devsim.task.domain.CheckDefinition(
                                "c1", "command.exists", 1, null, null, null,
                                java.util.Map.of("command", "ls"), null, null)),
                null, hints, null);
        AssistancePolicy assistance = new AssistancePolicy(
                new AssistancePolicy.AgentPolicy(true, "guided", null, null, behavior));
        return new TaskDefinition("simulator.dev/v1alpha1", "Task",
                new TaskMetadata("t", "1.0.0", "标题", null, null, null, null),
                null, null, null, List.of(step),
                new CompletionPolicy(List.of("s1"), null), assistance, null);
    }

    private static AssistancePolicy.AgentPolicy.Behavior behavior(String strategy,
                                                                  Boolean mayExecute,
                                                                  Integer revealAfter) {
        return new AssistancePolicy.AgentPolicy.Behavior(strategy, mayExecute, null, revealAfter);
    }

    private static StepDefinition.Hint solutionHint() {
        return new StepDefinition.Hint("h-s", null, "solution", "完整命令在此");
    }

    @Test
    void progressiveHintsWithSolutionAndThresholdIsValid() {
        List<ValidationIssue> issues = validator.validate(
                task(behavior("progressive-hints", false, 6), List.of(solutionHint())));
        assertThat(issues).isEmpty();
    }

    @Test
    void mayExecuteCommandsTrueIsRejected() {
        List<ValidationIssue> issues = validator.validate(
                task(behavior("progressive-hints", true, null), List.of()));
        assertThat(issues).extracting(ValidationIssue::code)
                .contains("TASK_DEF_AGENT_EXECUTION_FORBIDDEN");
    }

    @Test
    void directStrategyIsRejected() {
        List<ValidationIssue> issues = validator.validate(
                task(behavior("direct", false, null), List.of()));
        assertThat(issues).extracting(ValidationIssue::code)
                .contains("TASK_DEF_STRATEGY_DIRECT_FORBIDDEN");
    }

    @Test
    void solutionHintWithoutThresholdIsRejected() {
        List<ValidationIssue> issues = validator.validate(
                task(behavior("progressive-hints", false, null), List.of(solutionHint())));
        assertThat(issues).extracting(ValidationIssue::code)
                .contains("TASK_DEF_SOLUTION_HINT_WITHOUT_THRESHOLD");
    }

    @Test
    void thresholdWithoutSolutionHintIsAccepted() {
        // 作者先备阈值后补内容属正常工作流；门 3 本就因无作者内容闭合（ADR P4 注记：
        // 校验模型无 warning 严重级，不做 reveal-threshold-unused 提示）
        List<ValidationIssue> issues = validator.validate(
                task(behavior("progressive-hints", false, 6), List.of()));
        assertThat(issues).isEmpty();
    }

    @Test
    void nullBehaviorIsAccepted() {
        TaskDefinition definition = task(null, List.of());
        assertThat(validator.validate(definition)).isEmpty();
    }
}
