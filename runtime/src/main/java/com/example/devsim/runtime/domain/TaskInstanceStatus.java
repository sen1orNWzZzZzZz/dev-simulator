package com.example.devsim.runtime.domain;

/** Instance lifecycle. Terminal states: COMPLETED, EXPIRED, TERMINATED. */
public enum TaskInstanceStatus {
    CREATED, PROVISIONING, RUNNING, BLOCKED, COMPLETED, EXPIRED, TERMINATED;

    public boolean isTerminal() {
        return this == COMPLETED || this == EXPIRED || this == TERMINATED;
    }
}
