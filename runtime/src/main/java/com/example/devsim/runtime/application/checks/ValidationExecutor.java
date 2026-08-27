package com.example.devsim.runtime.application.checks;

import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.sandbox.domain.SandboxExecutor;

import java.util.List;
import java.util.UUID;

/**
 * ADR-001 D5：验证执行 SPI。P1 唯一实现为 NativeCheckerExecutor（现有 8 种
 * 基础 Checker，进程内执行）；P2 的 TaskRunnerExecutor（task.test@1 固定
 * Runner 镜像）实现同一接口。实现必须在事务外执行，不得持有数据库连接。
 */
public interface ValidationExecutor {

    /** 逐条执行计划中的 check，返回与计划一一对应的结果（含 checkId 以便持久化配对）。 */
    List<ExecutedValidation> execute(ValidationPlan plan, SandboxExecutor sandbox,
                                     UUID instanceId, String stepKey);

    /** 单个 check 的执行结果，与计划项按 checkId 配对。 */
    record ExecutedValidation(String checkId, CheckResult result) {
    }
}
