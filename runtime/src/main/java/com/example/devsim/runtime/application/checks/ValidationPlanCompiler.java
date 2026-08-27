package com.example.devsim.runtime.application.checks;

import com.example.devsim.checker.domain.ConditionEvaluator;
import com.example.devsim.shared.time.SimpleDuration;
import com.example.devsim.task.domain.CheckDefinition;
import com.example.devsim.task.domain.ConditionNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * ADR-001 D5：把步骤完成条件（或 finalChecks 列表）编译为不可变 ValidationPlan。
 * 纯函数，无副作用；单 check 超时的平台封顶（默认 120s）在此钳制——任务包可自定义
 * 超时但更长的部分被截断，防止占死 HTTP 工作线程。
 */
@Component
public class ValidationPlanCompiler {

    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);

    private final Duration maxCheckTimeout;

    public ValidationPlanCompiler(@Value("${devsim.checks.max-timeout:120s}") String maxCheckTimeout) {
        this.maxCheckTimeout = Duration.parse("PT" + maxCheckTimeout);
    }

    /** 步骤完成条件树 → 计划（深度优先，与 ConditionEvaluator.evaluate 同序）。 */
    public ValidationPlan compile(ConditionNode completion) {
        return compileChecks(ConditionEvaluator.collectChecks(completion));
    }

    /** finalChecks 等直接给出的 check 列表 → 计划。 */
    public ValidationPlan compileChecks(List<CheckDefinition> definitions) {
        return new ValidationPlan(definitions.stream()
                .map(d -> new ValidationPlan.PlannedCheck(d, clampedTimeout(d)))
                .toList());
    }

    private Duration clampedTimeout(CheckDefinition check) {
        Duration timeout = check.timeout() != null ? SimpleDuration.parse(check.timeout()) : DEFAULT_TIMEOUT;
        // 平台封顶（P2：任务包超时无上限会占死 HTTP 工作线程）
        return timeout.compareTo(maxCheckTimeout) > 0 ? maxCheckTimeout : timeout;
    }
}
