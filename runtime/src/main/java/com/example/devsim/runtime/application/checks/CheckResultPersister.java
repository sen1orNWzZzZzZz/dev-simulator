package com.example.devsim.runtime.application.checks;

import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.checker.domain.CheckStatus;
import com.example.devsim.checker.domain.ConditionEvaluator;
import com.example.devsim.runtime.application.activity.ActivityRecorder;
import com.example.devsim.runtime.domain.CheckRunStateMachine;
import com.example.devsim.runtime.domain.CheckRunStatus;
import com.example.devsim.runtime.infrastructure.CheckExecutionEntity;
import com.example.devsim.runtime.infrastructure.CheckExecutionRepository;
import com.example.devsim.runtime.infrastructure.CheckRunEntity;
import com.example.devsim.runtime.infrastructure.CheckRunRepository;
import com.example.devsim.runtime.infrastructure.EvidenceEntity;
import com.example.devsim.runtime.infrastructure.EvidenceRepository;
import com.example.devsim.runtime.infrastructure.StepInstanceEntity;
import com.example.devsim.runtime.infrastructure.StepInstanceRepository;
import com.example.devsim.shared.events.EventPublisher;
import com.example.devsim.task.domain.StepDefinition;
import com.example.devsim.task.domain.TaskDefinition;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * ADR-001 D6 事务 B：把执行结果落库并推进状态。锁并重载 CheckRun
 * （findById，避免游离实体乐观锁冲突）→ 写 check_execution + evidence →
 * run 置终态 → 条件求值 → 步骤推进（经 StepCompletionService）。
 * 本事务之外不允许有 Docker/网络调用。
 */
@Service
@Profile("!cli")
public class CheckResultPersister {

    private final CheckRunRepository runs;
    private final CheckExecutionRepository executions;
    private final EvidenceRepository evidence;
    private final StepInstanceRepository steps;
    private final StepCompletionService completion;
    private final EventPublisher events;
    private final ActivityRecorder activity;
    private final ObjectMapper jsonMapper;

    public CheckResultPersister(CheckRunRepository runs, CheckExecutionRepository executions,
                                EvidenceRepository evidence, StepInstanceRepository steps,
                                StepCompletionService completion, EventPublisher events,
                                ActivityRecorder activity, ObjectMapper jsonMapper) {
        this.runs = runs;
        this.executions = executions;
        this.evidence = evidence;
        this.steps = steps;
        this.completion = completion;
        this.events = events;
        this.activity = activity;
        this.jsonMapper = jsonMapper;
    }

    @Transactional
    public PersistOutcome persist(UUID runId, TaskDefinition definition,
                                  List<ValidationExecutor.ExecutedValidation> results, String userId) {
        CheckRunEntity run = runs.findById(runId)
                .orElseThrow(() -> new IllegalStateException("CheckRun gone: " + runId));
        StepInstanceEntity step = steps.findById(run.getStepInstanceId())
                .orElseThrow(() -> new IllegalStateException("Step gone for run: " + runId));
        UUID instanceId = run.getTaskInstanceId();
        String stepKey = step.getStepKey();

        List<CheckExecutionEntity> rows = new ArrayList<>();
        Map<String, CheckStatus> statuses = new HashMap<>();
        List<CheckResult> raw = new ArrayList<>();
        for (ValidationExecutor.ExecutedValidation v : results) {
            CheckResult result = v.result();
            raw.add(result);
            CheckExecutionEntity row = new CheckExecutionEntity(
                    UUID.randomUUID(), run.getTenantId(), runId, instanceId, step.getId(),
                    v.checkId(), run.getTriggerType(), "RUNNING", run.getCommandId());
            finishRow(row, result);
            statuses.put(v.checkId(), result.status());
            rows.add(row);
            events.publish("task_instance", instanceId, "check-result", Map.of(
                    "stepId", stepKey, "checkId", v.checkId(),
                    "executionId", row.getId().toString(), "status", result.status().name()));
            // ADR-002 D5：检查结果进操作时间线（同 TX-B）；summary 截断后过脱敏管线
            activity.record(run.getTenantId(), instanceId, userId, stepKey, "check.completed",
                    ActivityRecorder.SOURCE_CHECK_ENGINE, ActivityRecorder.TRUST_PLATFORM,
                    Map.of("checkId", v.checkId(), "status", result.status().name(),
                            "summary", result.summary() == null ? "" : abbreviate(result.summary(), 512)));
        }

        CheckRunStatus verdict = CheckRunVerdict.fromResults(raw);
        CheckRunStateMachine.assertTransition(CheckRunStatus.RUNNING, verdict);
        run.finish(verdict.name());
        runs.save(run);

        // BE-002：只有终态 FAILED 计入 failedAttemptCount；ERROR/TIMEOUT/CANCELLED/PASSED
        // 不解锁 failedAttemptsGte 提示与 solution。步骤 save 在下方推进分支内完成（同一实体）。
        if (verdict == CheckRunStatus.FAILED) {
            step.recordFailedAttempt();
        }

        StepDefinition stepDef = definition.steps().stream()
                .filter(s -> s.id().equals(stepKey)).findFirst().orElseThrow();
        boolean stepPassed = ConditionEvaluator.evaluate(stepDef.completion(), statuses);
        String stepStatusAfter;
        boolean allRequiredPassed = false;
        if (stepPassed) {
            allRequiredPassed = completion.onStepPassed(step, instanceId, definition);
            stepStatusAfter = "PASSED";
        } else {
            completion.bounceToInProgress(step, instanceId);
            stepStatusAfter = "IN_PROGRESS";
        }
        return new PersistOutcome(rows, stepStatusAfter, allRequiredPassed);
    }

    /** 落单条执行 + 证据（finalChecks 复用，stepInstanceId/commandId 由 run 决定）。 */
    CheckExecutionEntity persistExecution(CheckRunEntity run, String checkId, CheckResult result) {
        CheckExecutionEntity row = new CheckExecutionEntity(
                UUID.randomUUID(), run.getTenantId(), run.getId(), run.getTaskInstanceId(),
                run.getStepInstanceId(), checkId, run.getTriggerType(), "RUNNING", run.getCommandId());
        finishRow(row, result);
        return row;
    }

    private void finishRow(CheckExecutionEntity row, CheckResult result) {
        row.finish(result.status().name(),
                result.summary() == null ? null : abbreviate(result.summary(), 1024),
                toJson(result.expected()), toJson(result.actual()), toJson(result.diagnostics()),
                result.duration().toMillis());
        // saveAndFlush：execution 与 evidence 无 ORM 关联（裸 UUID 列），Hibernate 不保证
        // 插入顺序——必须先把 execution 刷进库，否则 evidence 的外键在 flush 时可能违例。
        executions.saveAndFlush(row);
        for (var ev : result.evidence()) {
            evidence.save(new EvidenceEntity(UUID.randomUUID(), row.getTenantId(), row.getId(), ev.kind(),
                    abbreviate(ev.summary(), 512), toJson(ev.payload()), ev.sensitivity().name(), ev.redacted()));
        }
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

    public record PersistOutcome(List<CheckExecutionEntity> executions, String stepStatusAfter,
                                 boolean allRequiredPassed) {
    }
}
