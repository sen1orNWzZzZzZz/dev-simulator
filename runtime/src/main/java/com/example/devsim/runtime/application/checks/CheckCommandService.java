package com.example.devsim.runtime.application.checks;

import com.example.devsim.runtime.application.activity.ActivityRecorder;
import com.example.devsim.runtime.domain.CheckRunStateMachine;
import com.example.devsim.runtime.domain.CheckRunStatus;
import com.example.devsim.runtime.domain.StepStateMachine;
import com.example.devsim.runtime.domain.StepStatus;
import com.example.devsim.runtime.domain.TaskInstanceStatus;
import com.example.devsim.runtime.infrastructure.CheckRunEntity;
import com.example.devsim.runtime.infrastructure.CheckRunRepository;
import com.example.devsim.runtime.infrastructure.StepInstanceEntity;
import com.example.devsim.runtime.infrastructure.StepInstanceRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.shared.events.EventPublisher;
import com.example.devsim.task.application.TaskCatalogService;
import com.example.devsim.task.domain.StepDefinition;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * ADR-001 D5/D6 事务 A：检测命令接收。短事务内完成——实例/步骤守卫、
 * commandId 幂等判定（终态重放 / 活动冲突 409）、建 CheckRun(QUEUED→RUNNING)、
 * 步骤推进 CHECKING、outbox 事件。事务提交后才允许触碰 Docker/网络（D6）。
 *
 * 崩溃着陆态（ADR-001 P1 有意为之）：本事务提交后、TX-B 落结果前若 JVM 崩溃，
 * run 停在 RUNNING、步骤停在 CHECKING，由 P6 的 CheckRun Reaper 兜底；
 * 执行期异常由门面尽力降级为 ERROR（见 CheckEngine.runStepChecks）。
 */
@Service
@Profile("!cli")
public class CheckCommandService {

    private static final Logger log = LoggerFactory.getLogger(CheckCommandService.class);

    private final TaskInstanceRepository instances;
    private final StepInstanceRepository steps;
    private final CheckRunRepository runs;
    private final TaskReleaseRepository releases;
    private final TaskCatalogService catalog;
    private final ValidationPlanCompiler compiler;
    private final EventPublisher events;
    private final ActivityRecorder activity;
    private final ObjectMapper jsonMapper;

    public CheckCommandService(TaskInstanceRepository instances, StepInstanceRepository steps,
                               CheckRunRepository runs, TaskReleaseRepository releases,
                               TaskCatalogService catalog, ValidationPlanCompiler compiler,
                               EventPublisher events, ActivityRecorder activity, ObjectMapper jsonMapper) {
        this.instances = instances;
        this.steps = steps;
        this.runs = runs;
        this.releases = releases;
        this.catalog = catalog;
        this.compiler = compiler;
        this.events = events;
        this.activity = activity;
        this.jsonMapper = jsonMapper;
    }

    /**
     * @return 新建的活动 run（replayed=false），或命中幂等键的终态 run（replayed=true，
     *         plan/definition 为 null，由门面直接组装重放结果）
     */
    @Transactional
    public BeginOutcome begin(UUID instanceId, String stepKey, String commandId, String userId) {
        TaskInstanceEntity instance = instances.findById(instanceId)
                .orElseThrow(() -> ApiException.notFound("TASK_STATE_NOT_FOUND", "Instance not found: " + instanceId));
        if (userId != null && !instance.getUserId().equals(userId)) {
            throw ApiException.notFound("TASK_STATE_NOT_FOUND", "Instance not found: " + instanceId);
        }
        com.example.devsim.runtime.application.TaskRuntimeService.assertTenantVisible(instance);
        if (!TaskInstanceStatus.RUNNING.name().equals(instance.getStatus())) {
            throw ApiException.conflict("Instance is not RUNNING", Map.of("currentStatus", instance.getStatus()));
        }
        if (commandId != null) {
            var existing = runs.findByTaskInstanceIdAndCommandId(instanceId, commandId);
            if (existing.isPresent()) {
                CheckRunEntity run = existing.get();
                if (isActive(run)) {
                    throw ApiException.conflict("A check run is already running for command " + commandId,
                            Map.of("stepId", stepKey));
                }
                // 终态 run：幂等重放，不产生任何写入
                return new BeginOutcome(run, null, null, true);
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
        ValidationPlan plan = compiler.compile(stepDef.completion());

        CheckRunEntity run = new CheckRunEntity(
                UUID.randomUUID(), instance.getTenantId(), instanceId, step.getId(),
                "MANUAL", "QUEUED", commandId);
        run.setPlanJson(planSnapshot(plan));
        CheckRunStateMachine.assertTransition(CheckRunStatus.QUEUED, CheckRunStatus.RUNNING);
        run.markRunning();
        try {
            // saveAndFlush：让 uk_check_run_active_step 冲突在本事务内暴露，而不是延迟到提交
            runs.saveAndFlush(run);
        } catch (DataIntegrityViolationException e) {
            // 部分唯一索引：同一步骤的并发触发（双击/断网重试）→ 409 而非 500
            throw ApiException.conflict("A check for step " + stepKey + " is already running",
                    Map.of("stepId", stepKey));
        }

        StepStateMachine.assertTransition(current, StepStatus.CHECKING);
        step.setStatus(StepStatus.CHECKING.name());
        step.markEngagedIfFirst(); // P4：提示阶梯 afterSeconds 的首次参与时钟
        step.recordAttempt();
        steps.save(step);
        events.publish("task_instance", instanceId, "step-status",
                Map.of("stepId", stepKey, "status", "CHECKING"));
        // ADR-002 D5：检测触发进入操作时间线（同 TX-A 提交/回滚）；replayed 路径在上游已 return
        Map<String, Object> activityPayload = new java.util.LinkedHashMap<>();
        activityPayload.put("checkRunId", run.getId().toString());
        if (commandId != null) {
            activityPayload.put("commandId", commandId);
        }
        activityPayload.put("checks", plan.checks().stream().map(p -> p.definition().id()).toList());
        activity.record(instance.getTenantId(), instanceId, instance.getUserId(), stepKey,
                "check.requested",
                ActivityRecorder.SOURCE_CHECK_ENGINE, ActivityRecorder.TRUST_PLATFORM, activityPayload);
        return new BeginOutcome(run, plan, definition, false);
    }

    /**
     * 尽力降级：执行/持久化阶段抛错时把活动 run 置 ERROR 并放开步骤
     * （CHECKING→IN_PROGRESS），避免 uk_check_run_active_step 把步骤永久锁死。
     * 调用方须自行 catch 包裹（best-effort）。
     */
    @Transactional
    public void markRunError(UUID runId) {
        runs.findById(runId).ifPresent(run -> {
            CheckRunStatus status = CheckRunStatus.valueOf(run.getStatus());
            if (CheckRunStateMachine.canTransition(status, CheckRunStatus.ERROR)) {
                run.finish(CheckRunStatus.ERROR.name());
                runs.save(run);
            }
            if (run.getStepInstanceId() != null) {
                steps.findById(run.getStepInstanceId()).ifPresent(step -> {
                    if (StepStatus.CHECKING.name().equals(step.getStatus())) {
                        step.setStatus(StepStatus.IN_PROGRESS.name());
                        steps.save(step);
                        events.publish("task_instance", run.getTaskInstanceId(), "step-status",
                                Map.of("stepId", step.getStepKey(), "status", "IN_PROGRESS",
                                        "reason", "check-run-error"));
                    }
                });
            }
        });
    }

    private static boolean isActive(CheckRunEntity run) {
        return CheckRunStatus.QUEUED.name().equals(run.getStatus())
                || CheckRunStatus.RUNNING.name().equals(run.getStatus());
    }

    /** 计划快照（ADR-001 D4 plan_json）：只存 id/type/生效超时，不是完整定义。 */
    private String planSnapshot(ValidationPlan plan) {
        List<Map<String, String>> snapshot = plan.checks().stream()
                .map(p -> Map.of(
                        "id", p.definition().id(),
                        "type", p.definition().type(),
                        "timeout", p.timeout().toString()))
                .toList();
        try {
            return jsonMapper.writeValueAsString(snapshot);
        } catch (Exception e) {
            log.warn("Failed to serialize plan snapshot: {}", e.getMessage());
            return null;
        }
    }

    public record BeginOutcome(CheckRunEntity run, ValidationPlan plan,
                               TaskDefinition definition, boolean replayed) {
    }
}
