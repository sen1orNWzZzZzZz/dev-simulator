package com.example.devsim.checker.infrastructure;

import com.example.devsim.checker.domain.CheckContext;
import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.checker.domain.CheckStatus;
import com.example.devsim.sandbox.domain.SandboxExecutor;
import com.example.devsim.sandbox.domain.SandboxExecutor.ExecResult;
import com.example.devsim.sandbox.domain.SandboxExecutor.SandboxException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Base for checkers implemented as a read-only command inside the workspace container.
 * Arguments are always passed as an argv array; parameters are token-validated before
 * being placed into an argv slot.
 */
abstract class AbstractExecChecker {

    private static final Pattern SAFE_TOKEN = Pattern.compile("^[a-zA-Z0-9@%._/,:=+~-]+$");

    protected static String safeToken(String value, String paramName) {
        if (value == null || value.isBlank() || !SAFE_TOKEN.matcher(value).matches()) {
            throw new IllegalArgumentException("Parameter '" + paramName + "' contains unsafe characters");
        }
        return value;
    }

    protected CheckResult execToStatus(CheckContext ctx, List<String> argv,
                                       String passSummary, String failSummary, Object expected) {
        Instant start = Instant.now();
        try {
            ExecResult r = ctx.sandbox().exec(argv, ctx.timeout(), ctx.maxOutputBytes());
            Duration d = Duration.between(start, Instant.now());
            if (r.exitCode() == 0) {
                return CheckResult.passed(passSummary, r.stdout().trim()).withDuration(d);
            }
            CheckResult timeout = timeoutIfHardKill(ctx, r);
            if (timeout != null) {
                return timeout.withDuration(d);
            }
            String detail = r.stderr().isBlank() ? r.stdout() : r.stderr();
            return CheckResult.failed(failSummary, expected, abbreviate(detail.trim()), List.of()).withDuration(d);
        } catch (SandboxException e) {
            return CheckResult.error("Sandbox exec failed: " + e.getMessage(), List.of());
        }
    }

    /**
     * 容器内 timeout 命令的硬超时退出码（124=SIGTERM 超时、137=SIGKILL 补刀）：
     * 超时是平台问题，不算学员失败（CheckStatus 约定）。未命中返回 null。
     */
    protected static CheckResult timeoutIfHardKill(CheckContext ctx, ExecResult r) {
        if (r.exitCode() == 124 || r.exitCode() == 137) {
            return CheckResult.timeout("Check timed out after " + ctx.timeout().toSeconds() + "s", List.of());
        }
        return null;
    }

    protected static String abbreviate(String s) {
        return s.length() <= 500 ? s : s.substring(0, 500) + "…";
    }
}
