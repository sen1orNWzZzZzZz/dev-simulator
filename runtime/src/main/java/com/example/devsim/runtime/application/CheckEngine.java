package com.example.devsim.runtime.application;

import com.example.devsim.checker.domain.AssertionEngine;
import com.example.devsim.checker.domain.CheckContext;
import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.checker.domain.CheckStatus;
import com.example.devsim.checker.domain.Checker;
import com.example.devsim.checker.domain.CheckerRegistry;
import com.example.devsim.checker.domain.ConditionEvaluator;
import com.example.devsim.runtime.domain.StepStateMachine;
import com.example.devsim.runtime.domain.StepStatus;
import com.example.devsim.runtime.domain.TaskInstanceStatus;
import com.example.devsim.runtime.infrastructure.CheckExecutionEntity;
import com.example.devsim.runtime.infrastructure.CheckExecutionRepository;
import com.example.devsim.runtime.infrastructure.EvidenceEntity;
import com.example.devsim.runtime.infrastructure.EvidenceRepository;
import com.example.devsim.runtime.infrastructure.StepInstanceEntity;
import com.example.devsim.runtime.infrastructure.StepInstanceRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.sandbox.application.SandboxCoordinator;
import com.example.devsim.sandbox.domain.SandboxExecutor;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.shared.events.EventPublisher;
import com.example.devsim.shared.time.SimpleDuration;
import com.example.devsim.task.application.TaskCatalogService;
import com.example.devsim.task.domain.CheckDefinition;
import com.example.devsim.task.domain.StepDefinition;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The single trusted source of completion judgement (docs §8). Executes registered
 * checkers with hard timeouts, evaluates the restricted assertion AST, persists
 * executions + evidence, and drives step/task state via the centralized state machines.
 * FAILED = student target unmet; ERROR/TIMEOUT = platform problem, never a student failure.
 */
@Service
@Profile("!cli")
public class CheckEngine {

    private static final Logger log = LoggerFactory.getLogger(CheckEngine.class);
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);
    private static final long DEFAULT_MAX_OUTPUT = 64 * 1024;

    private final CheckerRegistry registry;
    private final AssertionEngine assertionEngine;
    private final TaskInstanceRepository instances;
    private final StepInstanceRepository steps;
    private final CheckExecutionRepository executions;
    private final EvidenceRepository evidence;
    private final TaskReleaseRepository releases;
    private final TaskCatalogService catalog;
    private final SandboxCoordinator sandboxCoordinator;
    private final EventPublisher events;
    private final ObjectMapper strictMapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);
    private final ObjectMapper jsonMapper;

    public CheckEngine(CheckerRegistry registry, AssertionEngine assertionEngine,
                       TaskInstanceRepository instances, StepInstanceRepository steps,
                       CheckExecutionRepository executions, EvidenceRepository evidence,
                       TaskReleaseRepository releases, TaskCatalogService catalog,
                       SandboxCoordinator sandboxCoordinator, EventPublisher events,
                       ObjectMapper jsonMapper) {
        this.registry = registry;
        this.assertionEngine = assertionEngine;
        this.instances = instances;
        this.steps = steps;
        this.executions = executions;
        this.evidence = evidence;
        this.releases = releases;
        this.catalog = catalog;
        this.sandboxCoordinator = sandboxCoordinator;
        this.events = events;
        this.jsonMapper = jsonMapper;
    }

    /** Manual trigger path (M1 主路径). Idempotent on commandId. */
    public StepCheckOutcome runStepChecks(UUID instanceId, String stepKey, String commandId, String userId) {
        TaskInstanceEntity instance = instances.findById(instanceId)
                .orElseThrow(() -> ApiException.notFound("TASK_STATE_NOT_FOUND", "Instance not found: " + instanceId));
        if (userId != null && !instance.getUserId().equals(userId)) {
            throw ApiException.notFound("TASK_STATE_NOT_FOUND", "Instance not found: " + instanceId);
        }
        if (!TaskInstanceStatus.RUNNING.name().equals(instance.getStatus())) {
            throw ApiException.conflict("Instance is not RUNNING", Map.of("currentStatus", instance.getStatus()));
        }
        if (commandId != null) {
            // 一次触发 = 每 check 一行，重放返回全部
            var replay = executions.findByTaskInstanceIdAndCommandIdOrderByStartedAtAsc(instanceId, commandId);
            if (!replay.isEmpty()) {
                StepInstanceEntity step = steps.findByTaskInstanceIdAndStepKey(instanceId, stepKey).orElseThrow();
                return new StepCheckOutcome(stepKey, step.getStatus(), true,
                        replay.stream().map(this::toResultView).toList(), instance.getStatus());
            }
        }

        StepInstanceEntity step = steps.findByTaskInstanceIdAndStepKey(instanceId, stepKey)
                .orElseThrow(() -> ApiException.notFound("TASK_STATE_NOT_FOUND",
                        "Step " + stepKey + " not in instance " + instanceId));
        StepStatus current = StepStatus.valueOf(step.getStatus());
        if (current != StepStatus.AVAILABLE && current != StepStatus.IN_PROGRESS) {
            throw ApiException.conflict("Step " + stepKey + " is " + current + ", cannot run checks",
                    Map.of("currentStatus", current.name()));
        }

        TaskReleaseEntity release = releases.findById(instance.getReleaseId()).orElseThrow();
        TaskDefinition definition = catalog.loadDefinition(release);
        StepDefinition stepDef = definition.steps().stream()
                .filter(s -> s.id().equals(stepKey)).findFirst().orElseThrow();

        StepStateMachine.assertTransition(current, StepStatus.CHECKING);
        step.setStatus(StepStatus.CHECKING.name());
        step.recordAttempt();
        steps.save(step);
        events.publish("task_instance", instanceId, "step-status",
                Map.of("stepId", stepKey, "status", "CHECKING"));

        List<CheckDefinition> checks = ConditionEvaluator.collectChecks(stepDef.completion());
        Map<String, CheckStatus> statuses = new HashMap<>();
        List<CheckResultView> results = new ArrayList<>();
        SandboxExecutor executor = sandboxCoordinator.executorFor(instanceId);

        for (CheckDefinition check : checks) {
            CheckExecutionEntity row = executions.save(new CheckExecutionEntity(
                    UUID.randomUUID(), instanceId, step.getId(), check.id(), "MANUAL", "RUNNING", commandId));
            CheckResult result = executeOne(check, executor, instanceId, stepKey);
            statuses.put(check.id(), result.status());
            finishExecution(row, result);
            events.publish("task_instance", instanceId, "check-result", Map.of(
                    "stepId", stepKey, "checkId", check.id(),
                    "executionId", row.getId().toString(), "status", result.status().name()));
            results.add(toResultView(row));
        }

        boolean stepPassed = ConditionEvaluator.evaluate(stepDef.completion(), statuses);
        String stepStatusAfter;
        if (stepPassed) {
            step.markPassed();
            steps.save(step);
            stepStatusAfter = "PASSED";
            events.publish("task_instance", instanceId, "step-status",
                    Map.of("stepId", stepKey, "status", "PASSED"));
            unlockDependents(instanceId, definition);
            tryCompleteTask(instance, definition);
        } else {
            StepStateMachine.assertTransition(StepStatus.CHECKING, StepStatus.IN_PROGRESS);
            step.setStatus(StepStatus.IN_PROGRESS.name());
            steps.save(step);
            stepStatusAfter = "IN_PROGRESS";
            events.publish("task_instance", instanceId, "step-status",
                    Map.of("stepId", stepKey, "status", "IN_PROGRESS"));
        }
        return new StepCheckOutcome(stepKey, stepStatusAfter, false, results, instance.getStatus());
    }

    /** Executes one check: resolve → bind params → run → assertion. Never throws for FAIL. */
    private CheckResult executeOne(CheckDefinition check, SandboxExecutor executor,
                                   UUID instanceId, String stepKey) {
        Instant start = Instant.now();
        Duration timeout = check.timeout() != null ? SimpleDuration.parse(check.timeout()) : DEFAULT_TIMEOUT;
        try {
            Checker<?> checker = registry.resolve(check.type(), check.effectiveCheckerVersion())
                    .orElseThrow(() -> new IllegalStateException(
                            "Checker not registered: " + check.type() + "@" + check.effectiveCheckerVersion()));
            CheckResult result = executeTyped(checker, check,
                    new CheckContext(executor, timeout, DEFAULT_MAX_OUTPUT,
                            instanceId.toString(), stepKey, check.id()));
            if (result.status() == CheckStatus.PASSED && check.assertion() != null) {
                AssertionEngine.Outcome outcome = assertionEngine.evaluate(check.assertion(), result.actual());
                if (!outcome.passed()) {
                    result = CheckResult.failed(outcome.message(), expectedOf(check), result.actual(),
                            result.diagnostics()).withEvidence(result.evidence());
                }
            }
            return result.withDuration(Duration.between(start, Instant.now()));
        } catch (IllegalArgumentException e) {
            // params binding / assertion shape problems — definition-side, surfaced as ERROR
            return CheckResult.error("CHECK_PARAMS_INVALID: " + e.getMessage(), List.of())
                    .withDuration(Duration.between(start, Instant.now()));
        } catch (Exception e) {
            log.warn("Check {} failed with exception: {}", check.id(), e.getMessage());
            return CheckResult.error("CHECK_EXECUTION_ERROR: " + e.getMessage(), List.of())
                    .withDuration(Duration.between(start, Instant.now()));
        }
    }

    @SuppressWarnings("unchecked")
    private <P> CheckResult executeTyped(Checker<?> checker, CheckDefinition check, CheckContext ctx) {
        Object params = strictMapper.convertValue(
                check.params() == null ? Map.of() : check.params(), checker.parameterType());
        return ((Checker<P>) checker).execute(ctx, (P) params);
    }

    private static Object expectedOf(CheckDefinition check) {
        var assertion = check.assertion();
        if (assertion == null) return null;
        if (assertion.equals() != null) return assertion.equals();
        if (assertion.contains() != null) return assertion.contains();
        if (assertion.matches() != null) return assertion.matches();
        if (assertion.greaterThan() != null) return assertion.greaterThan();
        if (assertion.between() != null) return assertion.between();
        if (assertion.jsonPath() != null) return assertion.jsonPath();
        if (assertion.rows() != null) return assertion.rows();
        return null;
    }

    private void finishExecution(CheckExecutionEntity row, CheckResult result) {
        row.finish(result.status().name(),
                result.summary() == null ? null : abbreviate(result.summary(), 1024),
                toJson(result.expected()), toJson(result.actual()), toJson(result.diagnostics()),
                result.duration().toMillis());
        executions.save(row);
        for (var ev : result.evidence()) {
            evidence.save(new EvidenceEntity(UUID.randomUUID(), row.getId(), ev.kind(),
                    abbreviate(ev.summary(), 512), toJson(ev.payload()), ev.sensitivity().name(), ev.redacted()));
        }
    }

    /** Steps that were waiting on now-passed dependencies become AVAILABLE. */
    private void unlockDependents(UUID instanceId, TaskDefinition definition) {
        List<StepInstanceEntity> rows = steps.findByTaskInstanceId(instanceId);
        Map<String, String> statusByKey = new HashMap<>();
        rows.forEach(r -> statusByKey.put(r.getStepKey(), r.getStatus()));
        for (StepDefinition def : definition.steps()) {
            if (def.dependsOn() == null || def.dependsOn().isEmpty()) continue;
            StepInstanceEntity row = rows.stream().filter(r -> r.getStepKey().equals(def.id())).findFirst().orElse(null);
            if (row == null || !StepStatus.LOCKED.name().equals(row.getStatus())) continue;
            boolean allDepsPassed = def.dependsOn().stream()
                    .allMatch(dep -> StepStatus.PASSED.name().equals(statusByKey.get(dep)));
            if (allDepsPassed) {
                StepStateMachine.assertTransition(StepStatus.LOCKED, StepStatus.AVAILABLE);
                row.setStatus(StepStatus.AVAILABLE.name());
                steps.save(row);
                events.publish("task_instance", instanceId, "step-status",
                        Map.of("stepId", def.id(), "status", "AVAILABLE"));
            }
        }
    }

    /** All required steps passed → run finalChecks (SYSTEM trigger) → COMPLETED. */
    private void tryCompleteTask(TaskInstanceEntity instance, TaskDefinition definition) {
        List<StepInstanceEntity> rows = steps.findByTaskInstanceId(instance.getId());
        Map<String, String> statusByKey = new HashMap<>();
        rows.forEach(r -> statusByKey.put(r.getStepKey(), r.getStatus()));
        boolean allRequiredPassed = definition.completion().requiredSteps().stream()
                .allMatch(req -> StepStatus.PASSED.name().equals(statusByKey.get(req)));
        if (!allRequiredPassed) {
            return;
        }
        List<CheckDefinition> finals = definition.completion().finalChecks() == null
                ? List.of() : definition.completion().finalChecks();
        if (!finals.isEmpty()) {
            SandboxExecutor executor = sandboxCoordinator.executorFor(instance.getId());
            for (CheckDefinition check : finals) {
                CheckExecutionEntity row = executions.save(new CheckExecutionEntity(
                        UUID.randomUUID(), instance.getId(), null, check.id(), "SYSTEM", "RUNNING", null));
                CheckResult result = executeOne(check, executor, instance.getId(), null);
                finishExecution(row, result);
                events.publish("task_instance", instance.getId(), "check-result", Map.of(
                        "checkId", check.id(), "executionId", row.getId().toString(),
                        "status", result.status().name(), "final", true));
                if (result.status() != CheckStatus.PASSED) {
                    return; // finalChecks failed: stay RUNNING, student keeps working
                }
            }
        }
        try {
            com.example.devsim.runtime.domain.TaskInstanceStateMachine.assertTransition(
                    TaskInstanceStatus.RUNNING, TaskInstanceStatus.COMPLETED);
            instance.markCompleted();
            instances.save(instance);
            events.publish("task_instance", instance.getId(), "task-completed", Map.of("status", "COMPLETED"));
            log.info("Instance {} COMPLETED", instance.getId());
        } catch (Exception e) {
            log.warn("Completion transition rejected for {}: {}", instance.getId(), e.getMessage());
        }
    }

    public CheckExecutionDetail getExecution(UUID executionId) {
        CheckExecutionEntity row = executions.findById(executionId)
                .orElseThrow(() -> ApiException.notFound("CHECK_NOT_FOUND", "Execution not found: " + executionId));
        List<EvidenceEntity> ev = evidence.findByCheckExecutionId(executionId);
        return new CheckExecutionDetail(toResultView(row), ev.stream()
                .map(e -> new EvidenceView(e.getKind(), e.getSummary(), e.getPayloadJson(),
                        e.getSensitivity(), e.isRedacted()))
                .toList());
    }

    private CheckResultView toResultView(CheckExecutionEntity row) {
        return new CheckResultView(row.getId(), row.getCheckKey(), row.getTriggerType(), row.getStatus(),
                row.getSummary(), row.getExpectedJson(), row.getActualJson(), row.getDiagnosticsJson(),
                row.getDurationMs(), row.getStartedAt(), row.getEndedAt());
    }

    private String toJson(Object value) {
        if (value == null) return null;
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (Exception e) {
            return "\"<unserializable>\"";
        }
    }

    private static String abbreviate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    public record CheckResultView(UUID executionId, String checkKey, String trigger, String status,
                                  String summary, String expectedJson, String actualJson,
                                  String diagnosticsJson, Long durationMs,
                                  Instant startedAt, Instant endedAt) {
    }

    public record EvidenceView(String kind, String summary, String payloadJson,
                               String sensitivity, boolean redacted) {
    }

    public record CheckExecutionDetail(CheckResultView execution, List<EvidenceView> evidence) {
    }

    public record StepCheckOutcome(String stepId, String stepStatus, boolean replayed,
                                   List<CheckResultView> results, String taskStatus) {
    }
}
