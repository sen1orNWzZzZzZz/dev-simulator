package com.example.devsim.checker.domain;

import com.example.devsim.task.domain.CheckDefinition;
import com.example.devsim.task.domain.ConditionNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ConditionEvaluatorTest {

    private static ConditionNode.Run check(String id) {
        return new ConditionNode.Run(new CheckDefinition(id, "command.exists", 1, null, null, null, null, null, null));
    }

    private static Map<String, CheckStatus> passed(String... ids) {
        Map<String, CheckStatus> m = new java.util.HashMap<>();
        for (String id : ids) m.put(id, CheckStatus.PASSED);
        return m;
    }

    @Test
    void allRequiresEveryChild() {
        ConditionNode node = new ConditionNode.All(List.of(check("a"), check("b")));
        assertThat(ConditionEvaluator.evaluate(node, passed("a", "b"))).isTrue();
        assertThat(ConditionEvaluator.evaluate(node, passed("a"))).isFalse();
    }

    @Test
    void anyRequiresOneChild() {
        ConditionNode node = new ConditionNode.Any(List.of(check("a"), check("b")));
        assertThat(ConditionEvaluator.evaluate(node, passed("b"))).isTrue();
        assertThat(ConditionEvaluator.evaluate(node, passed())).isFalse();
    }

    @Test
    void notInvertsChild() {
        ConditionNode node = new ConditionNode.Not(check("danger"));
        assertThat(ConditionEvaluator.evaluate(node, passed())).isTrue();
        assertThat(ConditionEvaluator.evaluate(node, passed("danger"))).isFalse();
    }

    @Test
    void failedCheckDoesNotPass() {
        ConditionNode node = new ConditionNode.All(List.of(check("a")));
        assertThat(ConditionEvaluator.evaluate(node, Map.of("a", CheckStatus.FAILED))).isFalse();
        assertThat(ConditionEvaluator.evaluate(node, Map.of("a", CheckStatus.ERROR))).isFalse();
    }

    @Test
    void nestedTreeMatchesDocExample() {
        // all: [process-running, any: [systemd-managed, manual-start], not: dangerous-public-bind]
        ConditionNode node = new ConditionNode.All(List.of(
                check("process-running"),
                new ConditionNode.Any(List.of(check("systemd-managed"), check("manual-start"))),
                new ConditionNode.Not(check("dangerous-public-bind"))));
        assertThat(ConditionEvaluator.evaluate(node, passed("process-running", "manual-start"))).isTrue();
        assertThat(ConditionEvaluator.evaluate(node, passed("process-running"))).isFalse();
        assertThat(ConditionEvaluator.evaluate(node, passed("process-running", "manual-start", "dangerous-public-bind"))).isFalse();
    }

    @Test
    void collectChecksIsDepthFirst() {
        ConditionNode node = new ConditionNode.All(List.of(
                check("a"),
                new ConditionNode.Any(List.of(check("b"), check("c")))));
        assertThat(ConditionEvaluator.collectChecks(node).stream().map(CheckDefinition::id))
                .containsExactly("a", "b", "c");
    }
}
