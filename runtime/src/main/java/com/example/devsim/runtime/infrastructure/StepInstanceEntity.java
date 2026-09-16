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

    /** ADR-003：冗余自父实例（组合外键/审计/RLS 准备，设计文档 §9.1）。 */
    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "task_instance_id", nullable = false)
    private UUID taskInstanceId;

    @Column(name = "step_key", nullable = false)
    private String stepKey;

    /** LOCKED / AVAILABLE / IN_PROGRESS / CHECKING / PASSED / BLOCKED */
    @Column(nullable = false)
    private String status;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount = 0;

    /** BE-002：仅终态 FAILED 的 CheckRun 计数（提示阶梯 failedAttemptsGte / solution 门槛的唯一输入）。 */
    @Column(name = "failed_attempt_count", nullable = false)
    private int failedAttemptCount = 0;

    @Column(name = "last_check_at")
    private Instant lastCheckAt;

    @Column(name = "passed_at")
    private Instant passedAt;

    /** 首次实际参与时间（首次进入检测时记录；ADR-002 P4 提示阶梯 afterSeconds 的时钟）。 */
    @Column(name = "started_at")
    private Instant startedAt;

    protected StepInstanceEntity() {
    }

    public StepInstanceEntity(UUID id, UUID tenantId, UUID taskInstanceId, String stepKey, String status) {
        this.id = id;
        this.tenantId = tenantId;
        this.taskInstanceId = taskInstanceId;
        this.stepKey = stepKey;
        this.status = status;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getTaskInstanceId() { return taskInstanceId; }
    public String getStepKey() { return stepKey; }
    public String getStatus() { return status; }
    public int getAttemptCount() { return attemptCount; }
    public int getFailedAttemptCount() { return failedAttemptCount; }
    public Instant getLastCheckAt() { return lastCheckAt; }
    public Instant getPassedAt() { return passedAt; }
    public Instant getStartedAt() { return startedAt; }

    public void setStatus(String status) {
        this.status = status;
    }

    /** 首次参与才记录；后续复检/回退不重置（afterSeconds 从首次参与起算）。 */
    public void markEngagedIfFirst() {
        if (startedAt == null) {
            startedAt = Instant.now();
        }
    }

    public void recordAttempt() {
        this.attemptCount++;
        this.lastCheckAt = Instant.now();
    }

    /** BE-002：仅当 CheckRun 终态判定为 FAILED 时由 CheckResultPersister 调用。 */
    public void recordFailedAttempt() {
        this.failedAttemptCount++;
    }

    public void markPassed() {
        this.status = "PASSED";
        this.passedAt = Instant.now();
    }
}
