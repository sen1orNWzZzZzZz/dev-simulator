package com.example.devsim.task.application;

import com.example.devsim.checker.domain.CheckerRegistry;
import com.example.devsim.checker.domain.ConditionEvaluator;
import com.example.devsim.shared.error.ValidationIssue;
import com.example.devsim.shared.time.SimpleDuration;
import com.example.devsim.task.domain.AssistancePolicy;
import com.example.devsim.task.domain.CheckDefinition;
import com.example.devsim.task.domain.StepDefinition;
import com.example.devsim.task.domain.TaskDefinition;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Semantic validation beyond JSON Schema: id uniqueness, DAG integrity, reference
 * reachability, checker resolution, and teaching-quality minimums (every step must
 * declare at least one check).
 */
@Component
public class TaskSemanticValidator {

    private final CheckerRegistry checkerRegistry;

    public TaskSemanticValidator(CheckerRegistry checkerRegistry) {
        this.checkerRegistry = checkerRegistry;
    }

    public List<ValidationIssue> validate(TaskDefinition task) {
        List<ValidationIssue> issues = new ArrayList<>();
        Map<String, StepDefinition> stepsById = indexSteps(task, issues);
        checkDependencies(stepsById, issues);
        checkRequiredSteps(task, stepsById, issues);
        validateChecks(task, issues);
        validateAgentBehavior(task, issues);
        return issues;
    }

    /**
     * ADR-002 P4 YAML 收紧（RFC §1/§4.3/§11）：作者可配置答疑深度，不能扩大平台权限。
     * mayExecuteCommands 首期强制 false；direct 策略必须平台开关（P4 不提供 → 拒绝导入）；
     * solution 级 hint 必须配 revealAnswerAfterAttempts 阈值（否则永远锁死，属作者笔误）。
     */
    private void validateAgentBehavior(TaskDefinition task, List<ValidationIssue> issues) {
        if (task.assistance() == null || task.assistance().agent() == null) {
            return;
        }
        AssistancePolicy.AgentPolicy.Behavior behavior = task.assistance().agent().behavior();
        if (behavior == null) {
            return;
        }
        String base = "assistance.agent.behavior";
        if (Boolean.TRUE.equals(behavior.mayExecuteCommands())) {
            issues.add(ValidationIssue.semantic("TASK_DEF_AGENT_EXECUTION_FORBIDDEN",
                    base + ".mayExecuteCommands",
                    "mayExecuteCommands must be false — the platform never grants execution tools (ADR-002 D1)"));
        }
        if ("direct".equals(behavior.strategy())) {
            issues.add(ValidationIssue.semantic("TASK_DEF_STRATEGY_DIRECT_FORBIDDEN",
                    base + ".strategy",
                    "strategy 'direct' requires a platform-level course policy switch that does not exist yet — use progressive-hints"));
        }
        boolean hasSolutionHint = task.steps() != null && task.steps().stream()
                .flatMap(s -> s.hints() == null ? java.util.stream.Stream.<StepDefinition.Hint>empty()
                        : s.hints().stream())
                .anyMatch(h -> "solution".equals(h.level()));
        if (hasSolutionHint && behavior.revealAnswerAfterAttempts() == null) {
            issues.add(ValidationIssue.semantic("TASK_DEF_SOLUTION_HINT_WITHOUT_THRESHOLD",
                    base + ".revealAnswerAfterAttempts",
                    "A solution-level hint is permanently locked without revealAnswerAfterAttempts — declare the attempt threshold"));
        }
    }

    private Map<String, StepDefinition> indexSteps(TaskDefinition task, List<ValidationIssue> issues) {
        Map<String, StepDefinition> byId = new LinkedHashMap<>();
        List<StepDefinition> steps = task.steps() == null ? List.of() : task.steps();
        for (int i = 0; i < steps.size(); i++) {
            StepDefinition s = steps.get(i);
            if (s.id() == null) {
                issues.add(ValidationIssue.semantic("TASK_DEF_STEP_ID_MISSING", "steps[" + i + "]", "Step id is required"));
                continue;
            }
            if (byId.putIfAbsent(s.id(), s) != null) {
                issues.add(ValidationIssue.semantic("TASK_DEF_DUPLICATE_STEP", "steps[" + i + "].id",
                        "Duplicate step id '" + s.id() + "'"));
            }
        }
        return byId;
    }

    private void checkDependencies(Map<String, StepDefinition> stepsById, List<ValidationIssue> issues) {
        stepsById.forEach((id, step) -> {
            if (step.dependsOn() == null) return;
            for (String dep : step.dependsOn()) {
                if (!stepsById.containsKey(dep)) {
                    issues.add(ValidationIssue.semantic("TASK_DEF_UNKNOWN_DEPENDENCY",
                            "steps[" + id + "].dependsOn", "dependsOn references unknown step '" + dep + "'"));
                }
            }
        });
        // DAG: DFS three-color cycle detection.
        Map<String, Integer> color = new HashMap<>(); // 0=unvisited implicit, 1=in stack, 2=done
        Deque<String> stack = new ArrayDeque<>();
        for (String start : stepsById.keySet()) {
            if (color.getOrDefault(start, 0) != 0) continue;
            stack.push(start);
            color.put(start, 1);
            Map<String, Integer> childIndex = new HashMap<>();
            while (!stack.isEmpty()) {
                String current = stack.peek();
                List<String> deps = depsOf(stepsById.get(current));
                int idx = childIndex.getOrDefault(current, 0);
                if (idx >= deps.size()) {
                    color.put(current, 2);
                    stack.pop();
                    continue;
                }
                childIndex.put(current, idx + 1);
                String dep = deps.get(idx);
                if (!stepsById.containsKey(dep)) continue; // already reported
                int c = color.getOrDefault(dep, 0);
                if (c == 1) {
                    issues.add(ValidationIssue.semantic("TASK_DEF_DEPENDENCY_CYCLE",
                            "steps." + current + ".dependsOn",
                            "Dependency cycle detected involving '" + current + "' and '" + dep + "'"));
                } else if (c == 0) {
                    color.put(dep, 1);
                    stack.push(dep);
                }
            }
        }
    }

    private void checkRequiredSteps(TaskDefinition task, Map<String, StepDefinition> stepsById, List<ValidationIssue> issues) {
        if (task.completion() == null || task.completion().requiredSteps() == null) return;
        Set<String> seen = new HashSet<>();
        for (String required : task.completion().requiredSteps()) {
            if (!seen.add(required)) {
                issues.add(ValidationIssue.semantic("TASK_DEF_DUPLICATE_REQUIRED_STEP",
                        "completion.requiredSteps", "Duplicate required step '" + required + "'"));
                continue;
            }
            StepDefinition step = stepsById.get(required);
            if (step == null) {
                issues.add(ValidationIssue.semantic("TASK_DEF_UNKNOWN_REQUIRED_STEP",
                        "completion.requiredSteps", "requiredSteps references unknown step '" + required + "'"));
            } else if (step.isOptional()) {
                issues.add(ValidationIssue.semantic("TASK_DEF_OPTIONAL_REQUIRED_STEP",
                        "completion.requiredSteps", "Step '" + required + "' is optional and cannot be required"));
            }
        }
    }

    private void validateChecks(TaskDefinition task, List<ValidationIssue> issues) {
        Map<String, String> checkOwners = new HashMap<>(); // checkId -> first location
        List<StepDefinition> steps = task.steps() == null ? List.of() : task.steps();
        for (StepDefinition step : steps) {
            String base = "steps." + step.id() + ".completion";
            if (step.completion() == null) {
                issues.add(ValidationIssue.semantic("TASK_DEF_STEP_WITHOUT_COMPLETION", base,
                        "Step '" + step.id() + "' must declare a completion rule"));
                continue;
            }
            List<CheckDefinition> checks = ConditionEvaluator.collectChecks(step.completion());
            if (checks.isEmpty()) {
                issues.add(ValidationIssue.semantic("TASK_DEF_STEP_WITHOUT_CHECK", base,
                        "Step '" + step.id() + "' has no checks — a step must verify an observable state"));
            }
            checks.forEach(check -> validateCheck(check, base, checkOwners, issues));
        }
        List<CheckDefinition> finals = task.completion() == null || task.completion().finalChecks() == null
                ? List.of() : task.completion().finalChecks();
        finals.forEach(check -> validateCheck(check, "completion.finalChecks", checkOwners, issues));
    }

    private void validateCheck(CheckDefinition check, String base, Map<String, String> owners, List<ValidationIssue> issues) {
        String path = base + ".check[" + (check.id() == null ? "?" : check.id()) + "]";
        if (check.id() != null) {
            String first = owners.putIfAbsent(check.id(), path);
            if (first != null) {
                issues.add(ValidationIssue.semantic("TASK_DEF_DUPLICATE_CHECK", path + ".id",
                        "Duplicate check id '" + check.id() + "' (first declared at " + first + ")"));
            }
        }
        if (check.type() != null && !checkerRegistry.exists(check.type(), check.effectiveCheckerVersion())) {
            issues.add(ValidationIssue.semantic("TASK_DEF_UNKNOWN_CHECKER", path + ".type",
                    "No registered checker '" + check.type() + "@" + check.effectiveCheckerVersion()
                            + "' — only capability-catalog checkers may be used"));
        }
        if (check.timeout() != null) {
            try {
                SimpleDuration.parse(check.timeout());
            } catch (IllegalArgumentException e) {
                issues.add(ValidationIssue.semantic("TASK_DEF_BAD_TIMEOUT", path + ".timeout", e.getMessage()));
            }
        }
        if (check.trigger() != null && "interval".equals(check.trigger().type())
                && (check.trigger().intervalSeconds() == null || check.trigger().intervalSeconds() < 5)) {
            issues.add(ValidationIssue.semantic("TASK_DEF_INTERVAL_TOO_SHORT", path + ".trigger.intervalSeconds",
                    "Interval trigger must be >= 5 seconds"));
        }
        if (check.assertion() != null && check.assertion().activeOperators().size() != 1) {
            issues.add(ValidationIssue.semantic("TASK_DEF_BAD_ASSERTION", path + ".assertion",
                    "Assertion must set exactly one operator, found " + check.assertion().activeOperators()));
        }
    }

    private static List<String> depsOf(StepDefinition step) {
        return step.dependsOn() == null ? List.of() : step.dependsOn();
    }
}
