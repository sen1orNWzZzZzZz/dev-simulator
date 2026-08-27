package com.example.devsim.runtime.application.checks;

import com.example.devsim.runtime.domain.StepStateMachine;
import com.example.devsim.runtime.domain.StepStatus;
import com.example.devsim.runtime.infrastructure.StepInstanceEntity;
import com.example.devsim.runtime.infrastructure.StepInstanceRepository;
import com.example.devsim.shared.events.EventPublisher;
import com.example.devsim.task.domain.StepDefinition;
import com.example.devsim.task.domain.TaskDefinition;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * ADR-001 D5：步骤推进与任务完成判定。不自带事务边界——方法总是在
 * 调用方（CheckResultPersister / FinalCheckService）的事务内执行。
 */
@Component
public class StepCompletionService {

    private final StepInstanceRepository steps;
    private final EventPublisher events;

    public StepCompletionService(StepInstanceRepository steps, EventPublisher events) {
        this.steps = steps;
        this.events = events;
    }

    /** 步骤检测未过：CHECKING → IN_PROGRESS。 */
    public void bounceToInProgress(StepInstanceEntity step, UUID instanceId) {
        StepStateMachine.assertTransition(StepStatus.CHECKING, StepStatus.IN_PROGRESS);
        step.setStatus(StepStatus.IN_PROGRESS.name());
        steps.save(step);
        events.publish("task_instance", instanceId, "step-status",
                Map.of("stepId", step.getStepKey(), "status", "IN_PROGRESS"));
    }

    /** 步骤通过：置 PASSED + 解锁依赖；返回是否所有必做步骤均已通过。 */
    public boolean onStepPassed(StepInstanceEntity step, UUID instanceId, TaskDefinition definition) {
        step.markPassed();
        steps.save(step);
        events.publish("task_instance", instanceId, "step-status",
                Map.of("stepId", step.getStepKey(), "status", "PASSED"));
        unlockDependents(instanceId, definition);
        return allRequiredPassed(instanceId, definition);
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

    public boolean allRequiredPassed(UUID instanceId, TaskDefinition definition) {
        List<StepInstanceEntity> rows = steps.findByTaskInstanceId(instanceId);
        Map<String, String> statusByKey = new HashMap<>();
        rows.forEach(r -> statusByKey.put(r.getStepKey(), r.getStatus()));
        return definition.completion().requiredSteps().stream()
                .allMatch(req -> StepStatus.PASSED.name().equals(statusByKey.get(req)));
    }
}
