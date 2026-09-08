package com.example.devsim.runtime.application;

import com.example.devsim.runtime.application.checks.CheckCommandService;
import com.example.devsim.runtime.application.checks.CheckResultPersister;
import com.example.devsim.runtime.application.checks.FinalCheckService;
import com.example.devsim.runtime.application.checks.ValidationExecutor;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The single trusted source of completion judgement (docs §8) — ADR-001 P1 起为薄门面：
 * 对外保持同步 API 不变，内部委派给 checks 编排模块（CheckCommandService 事务 A →
 * ValidationExecutor 事务外执行 → CheckResultPersister 事务 B → FinalCheckService）。
 * FAILED = student target unmet; ERROR/TIMEOUT = platform problem, never a student failure.
 */
@Service
@Profile("!cli")
public class CheckEngine {

    private static final Logger log = LoggerFactory.getLogger(CheckEngine.class);

    private final CheckCommandService commandService;
    private final CheckResultPersister persister;
    private final FinalCheckService finalCheckService;
    private final ValidationExecutor validationExecutor;
    private final SandboxCoordinator sandboxCoordinator;
    private final TaskInstanceRepository instances;
    private final StepInstanceRepository steps;
    private final CheckExecutionRepository executions;
    private final EvidenceRepository evidence;

    public CheckEngine(CheckCommandService commandService, CheckResultPersister persister,
                       FinalCheckService finalCheckService, ValidationExecutor validationExecutor,
                       SandboxCoordinator sandboxCoordinator,
                       TaskInstanceRepository instances, StepInstanceRepository steps,
                       CheckExecutionRepository executions, EvidenceRepository evidence) {
        this.commandService = commandService;
        this.persister = persister;
        this.finalCheckService = finalCheckService;
        this.validationExecutor = validationExecutor;
        this.sandboxCoordinator = sandboxCoordinator;
        this.instances = instances;
        this.steps = steps;
        this.executions = executions;
        this.evidence = evidence;
    }

    /** Manual trigger path (M1 主路径). Idempotent on commandId（run 粒度，ADR-001 D4）. */
    public StepCheckOutcome runStepChecks(UUID instanceId, String stepKey, String commandId, String userId) {
        CheckCommandService.BeginOutcome begin = commandService.begin(instanceId, stepKey, commandId, userId);
        if (begin.replayed()) {
            // 终态 run 重放：不产生任何写入，直接还原该次触发的全部 check 结果
            StepInstanceEntity step = steps.findByTaskInstanceIdAndStepKey(instanceId, stepKey)
                    .orElseThrow(() -> ApiException.notFound("STEP_NOT_FOUND",
                            "Step " + stepKey + " not in instance " + instanceId));
            TaskInstanceEntity instance = instances.findById(instanceId).orElseThrow();
            List<CheckExecutionEntity> rows =
                    executions.findByCheckRunIdOrderByStartedAtAsc(begin.run().getId());
            return new StepCheckOutcome(stepKey, step.getStatus(), true,
                    rows.stream().map(this::toResultView).toList(), instance.getStatus(), begin.run().getId());
        }
        try {
            SandboxExecutor sandbox = sandboxCoordinator.executorFor(instanceId);
            List<ValidationExecutor.ExecutedValidation> results =
                    validationExecutor.execute(begin.plan(), sandbox, instanceId, stepKey);
            CheckResultPersister.PersistOutcome persisted =
                    persister.persist(begin.run().getId(), begin.definition(), results, userId);
            String taskStatus = persisted.allRequiredPassed()
                    ? finalCheckService.runFinalChecks(instanceId)
                    : instances.findById(instanceId).orElseThrow().getStatus();
            return new StepCheckOutcome(stepKey, persisted.stepStatusAfter(), false,
                    persisted.executions().stream().map(this::toResultView).toList(),
                    taskStatus, begin.run().getId());
        } catch (RuntimeException e) {
            // 崩溃着陆态保护（ADR-001 P1 interim）：执行/持久化异常时尽力把 run 置 ERROR
            // 并放开步骤，避免 uk_check_run_active_step 把步骤永久锁死；
            // JVM 崩溃（进程消失）场景仍停在 RUNNING/CHECKING，留给 P6 CheckRun Reaper。
            try {
                commandService.markRunError(begin.run().getId());
            } catch (RuntimeException suppressed) {
                log.warn("Failed to mark run {} as ERROR: {}", begin.run().getId(), suppressed.getMessage());
            }
            throw e;
        }
    }

    /**
     * 检测详情查询：属主或观察角色（INSTRUCTOR/PLATFORM_ADMIN）可见；
     * 证据 payload 仅 PUBLIC 或观察角色可见，避免敏感输出横向泄露。
     */
    public CheckExecutionDetail getExecution(UUID executionId, String userId, String role) {
        CheckExecutionEntity row = executions.findById(executionId)
                .orElseThrow(() -> ApiException.notFound("CHECK_NOT_FOUND", "Execution not found: " + executionId));
        TaskInstanceEntity instance = instances.findById(row.getTaskInstanceId())
                .orElseThrow(() -> ApiException.notFound("CHECK_NOT_FOUND", "Execution not found: " + executionId));
        boolean observer = "INSTRUCTOR".equals(role) || "PLATFORM_ADMIN".equals(role);
        if (!observer && (userId == null || !instance.getUserId().equals(userId))) {
            // 不暴露存在性：对他人实例统一 404
            throw ApiException.notFound("CHECK_NOT_FOUND", "Execution not found: " + executionId);
        }
        // ADR-003：观察角色同样不得跨租户（平台管理员豁免）
        TaskRuntimeService.assertTenantVisible(instance);
        boolean canSeePayload = observer;
        List<EvidenceEntity> ev = evidence.findByCheckExecutionId(executionId);
        return new CheckExecutionDetail(toResultView(row), ev.stream()
                .map(e -> new EvidenceView(e.getKind(), e.getSummary(),
                        canSeePayload || "PUBLIC".equals(e.getSensitivity()) ? e.getPayloadJson() : null,
                        e.getSensitivity(), e.isRedacted()))
                .toList());
    }

    private CheckResultView toResultView(CheckExecutionEntity row) {
        return new CheckResultView(row.getId(), row.getCheckKey(), row.getTriggerType(), row.getStatus(),
                row.getSummary(), row.getExpectedJson(), row.getActualJson(), row.getDiagnosticsJson(),
                row.getDurationMs(), row.getStartedAt(), row.getEndedAt());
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

    /** checkRunId：本次触发的 CheckRun 聚合 id（ADR-001 D4），重放时返回原 run。 */
    public record StepCheckOutcome(String stepId, String stepStatus, boolean replayed,
                                   List<CheckResultView> results, String taskStatus, UUID checkRunId) {
    }
}
