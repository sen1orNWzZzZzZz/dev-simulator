package com.example.devsim.runtime.domain;

/** One check trigger (ADR-001 D4 CheckRun aggregate). */
public enum CheckRunStatus {
    QUEUED, RUNNING, PASSED, FAILED, ERROR, TIMEOUT, CANCELLED
}
