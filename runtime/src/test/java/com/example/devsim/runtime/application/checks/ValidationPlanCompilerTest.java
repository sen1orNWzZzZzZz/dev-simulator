package com.example.devsim.runtime.application.checks;

import com.example.devsim.task.domain.CheckDefinition;
import com.example.devsim.task.domain.ConditionNode;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** ValidationPlanCompiler：纯函数编译 + 平台超时封顶钳制（ADR-001 D5）。 */
class ValidationPlanCompilerTest {

    private final ValidationPlanCompiler compiler = new ValidationPlanCompiler("120s");

    private static CheckDefinition check(String id, String timeout) {
        return new CheckDefinition(id, "command.exists", null, null, timeout, null,
                Map.of("command", "bash"), null, null);
    }

    @Test
    void defaultTimeoutIsFiveSeconds() {
        ValidationPlan plan = compiler.compileChecks(List.of(check("c1", null)));
        assertThat(plan.checks().get(0).timeout()).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void explicitTimeoutHonored() {
        ValidationPlan plan = compiler.compileChecks(List.of(check("c1", "10s")));
        assertThat(plan.checks().get(0).timeout()).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    void overCapTimeoutClampedToPlatformMax() {
        ValidationPlan plan = compiler.compileChecks(List.of(check("c1", "300s")));
        assertThat(plan.checks().get(0).timeout()).isEqualTo(Duration.ofSeconds(120));
    }

    @Test
    void compileCollectsConditionTreeDepthFirst() {
        ConditionNode tree = new ConditionNode.All(List.of(
                new ConditionNode.Run(check("c1", null)),
                new ConditionNode.Any(List.of(
                        new ConditionNode.Run(check("c2", null)),
                        new ConditionNode.Run(check("c3", null))))));
        ValidationPlan plan = compiler.compile(tree);
        assertThat(plan.checks().stream().map(p -> p.definition().id()).toList())
                .containsExactly("c1", "c2", "c3");
    }
}
