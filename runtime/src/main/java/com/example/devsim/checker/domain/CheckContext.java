package com.example.devsim.checker.domain;

import com.example.devsim.sandbox.domain.SandboxExecutor;

import java.time.Duration;

/**
 * Per-execution context handed to a checker: the restricted sandbox executor plus the
 * effective limits. Checkers must be idempotent, read-only-first and respect the limits.
 */
public record CheckContext(
        SandboxExecutor sandbox,
        Duration timeout,
        long maxOutputBytes,
        String taskInstanceId,
        String stepId,
        String checkId) {

    public static CheckContext forValidation() {
        return new CheckContext(null, Duration.ofSeconds(5), 64 * 1024, null, null, null);
    }
}
