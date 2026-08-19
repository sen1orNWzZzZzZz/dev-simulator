package com.example.devsim.runtime.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "step_instance")
public class StepInstanceEntity {

    @Id
    private UUID id;

    @Column(name = "task_instance_id", nullable = false)
    private UUID taskInstanceId;

    @Column(name = "step_key", nullable = false)
    private String stepKey;

    /** LOCKED / AVAILABLE / IN_PROGRESS / CHECKING / PASSED / BLOCKED */
    @Column(nullable = false)
    private String status;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount = 0;

    @Column(name = "last_check_at")
    private Instant lastCheckAt;

    @Column(name = "passed_at")
    private Instant passedAt;

    protected StepInstanceEntity() {
    }

    public StepInstanceEntity(UUID id, UUID taskInstanceId, String stepKey, String status) {
        this.id = id;
        this.taskInstanceId = taskInstanceId;
        this.stepKey = stepKey;
        this.status = status;
    }

    public UUID getId() { return id; }
    public UUID getTaskInstanceId() { return taskInstanceId; }
    public String getStepKey() { return stepKey; }
    public String getStatus() { return status; }
    public int getAttemptCount() { return attemptCount; }
    public Instant getLastCheckAt() { return lastCheckAt; }
    public Instant getPassedAt() { return passedAt; }

    public void setStatus(String status) {
        this.status = status;
    }

    public void recordAttempt() {
        this.attemptCount++;
        this.lastCheckAt = Instant.now();
    }

    public void markPassed() {
        this.status = "PASSED";
        this.passedAt = Instant.now();
    }
}
