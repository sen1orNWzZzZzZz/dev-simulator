package com.example.devsim.runtime.application.checks;

import com.example.devsim.task.domain.CheckDefinition;

import java.time.Duration;
import java.util.List;

/**
 * ADR-001 D5：一次 CheckRun 的不可变验证计划。由 ValidationPlanCompiler 从
 * 任务定义编译而来，超时已按平台上限钳制；执行期间不再读取任务定义。
 */
public record ValidationPlan(List<PlannedCheck> checks) {

    /** 计划中单个 check：定义 + 生效超时（平台封顶后）。 */
    public record PlannedCheck(CheckDefinition definition, Duration timeout) {
    }
}
