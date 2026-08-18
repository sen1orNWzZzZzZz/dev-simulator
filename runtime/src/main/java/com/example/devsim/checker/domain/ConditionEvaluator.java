package com.example.devsim.checker.domain;

import com.example.devsim.task.domain.CheckDefinition;
import com.example.devsim.task.domain.ConditionNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Evaluates a step's completion condition tree against per-check terminal statuses.
 * Pure function; no side effects.
 */
public final class ConditionEvaluator {

    private ConditionEvaluator() {
    }

    public static boolean evaluate(ConditionNode node, Map<String, CheckStatus> statuses) {
        if (node instanceof ConditionNode.All all) {
            return all.children().stream().allMatch(c -> evaluate(c, statuses));
        }
        if (node instanceof ConditionNode.Any any) {
            return any.children().stream().anyMatch(c -> evaluate(c, statuses));
        }
        if (node instanceof ConditionNode.Not not) {
            return !evaluate(not.child(), statuses);
        }
        if (node instanceof ConditionNode.Run run) {
            return statuses.getOrDefault(run.check().id(), CheckStatus.QUEUED) == CheckStatus.PASSED;
        }
        throw new IllegalStateException("Unknown condition node: " + node);
    }

    /** All check definitions referenced by the tree, depth-first. */
    public static List<CheckDefinition> collectChecks(ConditionNode node) {
        List<CheckDefinition> out = new ArrayList<>();
        collect(node, out);
        return out;
    }

    private static void collect(ConditionNode node, List<CheckDefinition> out) {
        switch (node) {
            case ConditionNode.All all -> all.children().forEach(c -> collect(c, out));
            case ConditionNode.Any any -> any.children().forEach(c -> collect(c, out));
            case ConditionNode.Not not -> collect(not.child(), out);
            case ConditionNode.Run run -> out.add(run.check());
        }
    }
}
