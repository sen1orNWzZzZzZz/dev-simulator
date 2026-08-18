package com.example.devsim.checker.domain;

/**
 * Outcome of a single check execution. FAILED means the student has not met the target;
 * ERROR/TIMEOUT mean the platform could not produce a reliable judgement and must never
 * be counted as a student failure.
 */
public enum CheckStatus {
    QUEUED, RUNNING, PASSED, FAILED, ERROR, TIMEOUT, CANCELLED;

    public boolean isTerminal() {
        return this == PASSED || this == FAILED || this == ERROR || this == TIMEOUT || this == CANCELLED;
    }

    public boolean countsAsStudentFailure() {
        return this == FAILED;
    }
}
