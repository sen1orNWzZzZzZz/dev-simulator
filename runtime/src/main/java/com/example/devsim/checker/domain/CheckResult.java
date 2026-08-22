package com.example.devsim.checker.domain;

import java.time.Duration;
import java.util.List;

/** Immutable outcome of one check execution, with explainable evidence. */
public record CheckResult(
        CheckStatus status,
        String summary,
        Object expected,
        Object actual,
        List<Evidence> evidence,
        List<Diagnostic> diagnostics,
        Duration duration,
        boolean retryable) {

    public static CheckResult passed(String summary, Object actual) {
        return new CheckResult(CheckStatus.PASSED, summary, null, actual, List.of(), List.of(), Duration.ZERO, false);
    }

    public static CheckResult failed(String summary, Object expected, Object actual, List<Diagnostic> diagnostics) {
        return new CheckResult(CheckStatus.FAILED, summary, expected, actual, List.of(), diagnostics, Duration.ZERO, false);
    }

    public static CheckResult error(String summary, List<Diagnostic> diagnostics) {
        return new CheckResult(CheckStatus.ERROR, summary, null, null, List.of(), diagnostics, Duration.ZERO, true);
    }

    /** 平台侧超时（不是学员做错）：与 ERROR 同类，可重试，永远不计学员失败。 */
    public static CheckResult timeout(String summary, List<Diagnostic> diagnostics) {
        return new CheckResult(CheckStatus.TIMEOUT, summary, null, null, List.of(), diagnostics, Duration.ZERO, true);
    }

    public CheckResult withDuration(Duration d) {
        return new CheckResult(status, summary, expected, actual, evidence, diagnostics, d, retryable);
    }

    public CheckResult withEvidence(List<Evidence> ev) {
        return new CheckResult(status, summary, expected, actual, List.copyOf(ev), diagnostics, duration, retryable);
    }

    /** Machine-readable diagnostic, e.g. REDIS_RUNTIME_CONFIG_MISMATCH. */
    public record Diagnostic(String code, String message) {
    }
}
