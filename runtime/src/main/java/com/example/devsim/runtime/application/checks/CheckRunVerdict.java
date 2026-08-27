package com.example.devsim.runtime.application.checks;

import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.checker.domain.CheckStatus;
import com.example.devsim.runtime.domain.CheckRunStatus;

import java.util.List;

/**
 * 一次 CheckRun 的汇总判定（与 V4 回填聚合规则一致）：
 * 全 PASSED → PASSED；有 FAILED → FAILED；有 TIMEOUT → TIMEOUT；否则 ERROR。
 * ERROR/TIMEOUT 是平台问题，永远不算学员失败（ADR-001 D9）。
 */
public final class CheckRunVerdict {

    private CheckRunVerdict() {
    }

    public static CheckRunStatus fromResults(List<CheckResult> results) {
        if (results.isEmpty()) {
            return CheckRunStatus.ERROR; // 无结果的 run 不应存在；防御性归类为平台问题
        }
        boolean allPassed = results.stream().allMatch(r -> r.status() == CheckStatus.PASSED);
        if (allPassed) {
            return CheckRunStatus.PASSED;
        }
        boolean anyFailed = results.stream().anyMatch(r -> r.status() == CheckStatus.FAILED);
        if (anyFailed) {
            return CheckRunStatus.FAILED;
        }
        boolean anyTimeout = results.stream().anyMatch(r -> r.status() == CheckStatus.TIMEOUT);
        return anyTimeout ? CheckRunStatus.TIMEOUT : CheckRunStatus.ERROR;
    }
}
