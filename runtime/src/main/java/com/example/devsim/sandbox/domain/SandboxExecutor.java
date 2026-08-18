package com.example.devsim.sandbox.domain;

import java.time.Duration;
import java.util.List;

/**
 * Minimal sandbox execution surface used by checkers. The Docker Desktop implementation
 * arrives in M1; checkers must only depend on this interface so they stay testable.
 * Implementations must invoke commands as an argument array, never via shell string.
 */
public interface SandboxExecutor {

    /**
     * Runs {@code argv} inside the task workspace container.
     *
     * @param argv       command and arguments; never joined into a shell string
     * @param timeout    hard timeout; the process is killed when exceeded
     * @param maxBytes   maximum captured output; output beyond is truncated and flagged
     */
    ExecResult exec(List<String> argv, Duration timeout, long maxBytes) throws SandboxException;

    class SandboxException extends Exception {
        public SandboxException(String message) {
            super(message);
        }

        public SandboxException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    record ExecResult(int exitCode, String stdout, String stderr, boolean truncated, Duration duration) {
    }
}
