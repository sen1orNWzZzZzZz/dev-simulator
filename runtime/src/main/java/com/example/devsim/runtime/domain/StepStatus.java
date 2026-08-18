package com.example.devsim.runtime.domain;

/** Per-step progress within one instance. */
public enum StepStatus {
    LOCKED, AVAILABLE, IN_PROGRESS, CHECKING, PASSED, BLOCKED
}
