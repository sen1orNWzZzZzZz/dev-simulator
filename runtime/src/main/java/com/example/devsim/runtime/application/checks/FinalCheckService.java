package com.example.devsim.runtime.application.checks;

import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.checker.domain.CheckStatus;
import com.example.devsim.runtime.application.activity.ActivityRecorder;
import com.example.devsim.runtime.domain.CheckRunStateMachine;
import com.example.devsim.runtime.domain.CheckRunStatus;
import com.example.devsim.runtime.domain.StepStateMachine;
import com.example.devsim.runtime.domain.StepStatus;
import com.example.devsim.runtime.domain.TaskInstanceStateMachine;
import com.example.devsim.runtime.domain.TaskInstanceStatus;
import com.example.devsim.runtime.infrastructure.CheckExecutionEntity;
import com.example.devsim.runtime.infrastructure.CheckRunEntity;
import com.example.devsim.runtime.infrastructure.CheckRunRepository;
import com.example.devsim.runtime.infrastructure.StepInstanceRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.sandbox.application.SandboxCoordinator;
import com.example.devsim.sandbox.domain.SandboxExecutor;
import com.example.devsim.shared.events.EventPublisher;
import com.example.devsim.task.application.TaskCatalogService;
import com.example.devsim.task.domain.CheckDefinition;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * ADR-001 D6 finalChecks：所有必做步骤 PASSED 后由门面在 TX-B 提交后调用，
 * 自带 TX-A′（建 SYSTEM run，stepInstanceId=null）→ 执行（事务外）→ TX-B′（落库 +
 * 完成/回退）循环。uk_check_run_active_final 冲突视为良性重复（并发完成路径）直接跳过。
 */
@Service
@Profile("!cli")
public class FinalCheckService {

    private static final Logger log = LoggerFactory.getLogger(FinalCheckService.class);

    private final TaskInstanceRepository instances;
    private final StepInstanceRepository steps;
    private final CheckRunRepository runs;
    private final TaskReleaseRepository releases;
    private final TaskCatalogService catalog;
    private final ValidationPlanCompiler compiler;
    private final ValidationExecutor executor;
    private final CheckResultPersister persister;
    private final StepCompletionService completion;
    private final SandboxCoordinator sandboxCoordinator;
    private final EventPublisher events;
    private final ActivityRecorder activity;
    private final TransactionTemplate tx;

    public FinalCheckService(TaskInstanceRepository instances, StepInstanceRepository steps,
                             CheckRunRepository runs, TaskReleaseRepository releases,
                             TaskCatalogService catalog, ValidationPlanCompiler compiler,
                             ValidationExecutor executor, CheckResultPersister persister,
                             StepCompletionService completion, SandboxCoordinator sandboxCoordinator,
                             EventPublisher events, ActivityRecorder activity,
                             PlatformTransactionManager txManager) {
        this.instances = instances;
        this.steps = steps;
        this.runs = runs;
        this.releases = releases;
        this.catalog = catalog;
        this.compiler = compiler;
        this.executor = executor;
        this.persister = persister;
        this.completion = completion;
        this.sandboxCoordinator = sandboxCoordinator;
        this.events = events;
        this.activity = activity;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * 必做步骤全过后执行 finalChecks 并完成（或回退）任务。
     *
     * @return 结束后的实例状态（COMPLETED 或仍为 RUNNING）
     */
    public String runFinalChecks(UUID instanceId) {
        TaskInstanceEntity instance = instances.findById(instanceId)
                .orElseThrow(() -> new IllegalStateException("Instance gone: " + instanceId));
        if (!TaskInstanceStatus.RUNNING.name().equals(instance.getStatus())) {
            return instance.getStatus();
        }
        TaskReleaseEntity release = releases.findById(instance.getReleaseId()).orElseThrow();
        TaskDefinition definition = catalog.loadDefinition(release);
        List<CheckDefinition> finals = definition.completion().finalChecks() == null
                ? List.of() : definition.completion().finalChecks();

        if (finals.isEmpty()) {
            complete(instanceId);
            return instances.findById(instanceId).orElseThrow().getStatus();
        }

        // 纯函数编译提前：TX-A′ 内即可带上计划快照与 check 列表
        ValidationPlan plan = compiler.compileChecks(finals);

        CheckRunEntity run;
        try {
            // TX-A′：建 final run（saveAndFlush 让 uk_check_run_active_final 冲突在事务内暴露）
            run = tx.execute(status -> {
                CheckRunEntity r = new CheckRunEntity(
                        UUID.randomUUID(), instance.getTenantId(), instanceId, null,
                        "SYSTEM", "QUEUED", null);
                r.setPlanJson(null);
                CheckRunStateMachine.assertTransition(CheckRunStatus.QUEUED, CheckRunStatus.RUNNING);
                r.markRunning();
                CheckRunEntity saved = runs.saveAndFlush(r);
                // ADR-002 D5：finalChecks 触发进操作时间线（stepKey=null 实例级，final 标记）
                activity.record(instance.getTenantId(), instanceId, instance.getUserId(), null,
                        "check.requested",
                        ActivityRecorder.SOURCE_CHECK_ENGINE, ActivityRecorder.TRUST_PLATFORM,
                        Map.of("checkRunId", saved.getId().toString(), "final", true,
                                "checks", plan.checks().stream().map(p -> p.definition().id()).toList()));
                return saved;
            });
        } catch (DataIntegrityViolationException e) {
            // 并发完成路径：另一触发已在跑 finalChecks —— 良性重复，直接跳过
            log.info("Final checks already running for instance {}, skipping duplicate", instanceId);
            return instances.findById(instanceId).orElseThrow().getStatus();
        }
        if (run == null) {
            return instances.findById(instanceId).orElseThrow().getStatus();
        }

        SandboxExecutor sandbox = sandboxCoordinator.executorFor(instanceId);
        List<ValidationExecutor.ExecutedValidation> results = executor.execute(plan, sandbox, instanceId, null);

        // TX-B′：落库 + 事件 + 完成或回退
        try {
            tx.executeWithoutResult(status -> {
                CheckRunEntity locked = runs.findById(run.getId()).orElseThrow();
                List<CheckResult> raw = results.stream().map(ValidationExecutor.ExecutedValidation::result).toList();
                for (ValidationExecutor.ExecutedValidation v : results) {
                    CheckExecutionEntity row = persister.persistExecution(locked, v.checkId(), v.result());
                    events.publish("task_instance", instanceId, "check-result", Map.of(
                            "checkId", v.checkId(), "executionId", row.getId().toString(),
                            "status", v.result().status().name(), "final", true));
                    // ADR-002 D5：finalChecks 结果进操作时间线（实例级事件，stepKey=null）
                    activity.record(instance.getTenantId(), instanceId, instance.getUserId(), null,
                            "check.completed",
                            ActivityRecorder.SOURCE_CHECK_ENGINE, ActivityRecorder.TRUST_PLATFORM,
                            Map.of("checkId", v.checkId(), "status", v.result().status().name(),
                                    "final", true,
                                    "summary", v.result().summary() == null ? ""
                                            : v.result().summary().substring(0,
                                                    Math.min(512, v.result().summary().length()))));
                }
                CheckRunStatus verdict = CheckRunVerdict.fromResults(raw);
                CheckRunStateMachine.assertTransition(CheckRunStatus.RUNNING, verdict);
                locked.finish(verdict.name());
                runs.save(locked);

                boolean allPassed = raw.stream().allMatch(r -> r.status() == CheckStatus.PASSED);
                if (allPassed) {
                    complete(instanceId);
                } else {
                    bounceLastRequiredStepForRetry(instanceId, definition);
                }
            });
        } catch (RuntimeException e) {
            // 同步骤 run 的崩溃保护：final run 卡住会锁死后续 finalChecks
            try {
                tx.executeWithoutResult(s -> runs.findById(run.getId()).ifPresent(r -> {
                    CheckRunStatus cur = CheckRunStatus.valueOf(r.getStatus());
                    if (CheckRunStateMachine.canTransition(cur, CheckRunStatus.ERROR)) {
                        r.finish(CheckRunStatus.ERROR.name());
                        runs.save(r);
                    }
                }));
            } catch (RuntimeException suppressed) {
                log.warn("Failed to mark final run {} as ERROR: {}", run.getId(), suppressed.getMessage());
            }
            throw e;
        }
        return instances.findById(instanceId).orElseThrow().getStatus();
    }

    private void complete(UUID instanceId) {
        try {
            TaskInstanceEntity instance = instances.findById(instanceId).orElseThrow();
            TaskInstanceStateMachine.assertTransition(
                    TaskInstanceStatus.RUNNING, TaskInstanceStatus.COMPLETED);
            instance.markCompleted();
            instances.save(instance);
            events.publish("task_instance", instanceId, "task-completed", Map.of("status", "COMPLETED"));
            log.info("Instance {} COMPLETED", instanceId);
        } catch (Exception e) {
            log.warn("Completion transition rejected for {}: {}", instanceId, e.getMessage());
        }
    }

    /** finalChecks 未过时把最后一个必做步骤退回 IN_PROGRESS，给学员"修复环境→重跑→复检"的入口。 */
    private void bounceLastRequiredStepForRetry(UUID instanceId, TaskDefinition definition) {
        List<String> required = definition.completion().requiredSteps();
        if (required.isEmpty()) {
            return;
        }
        String last = required.get(required.size() - 1);
        steps.findByTaskInstanceIdAndStepKey(instanceId, last).ifPresent(row -> {
            if (StepStatus.PASSED.name().equals(row.getStatus())) {
                StepStateMachine.assertTransition(StepStatus.PASSED, StepStatus.IN_PROGRESS);
                row.setStatus(StepStatus.IN_PROGRESS.name());
                steps.save(row);
                events.publish("task_instance", instanceId, "step-status",
                        Map.of("stepId", last, "status", "IN_PROGRESS", "reason", "final-check-failed"));
            }
        });
    }
}
