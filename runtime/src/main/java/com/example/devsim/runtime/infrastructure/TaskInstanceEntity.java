package com.example.devsim.runtime.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "task_instance")
public class TaskInstanceEntity {

    @Id
    private UUID id;

    /** ADR-003：归属租户（数据隔离边界，NOT NULL）。 */
    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Column(name = "release_id", nullable = false)
    private UUID releaseId;

    @Column(name = "sandbox_id")
    private UUID sandboxId;

    /** CREATED / PROVISIONING / RUNNING / BLOCKED / COMPLETED / EXPIRED / TERMINATED */
    @Column(nullable = false)
    private String status;

    @Column(name = "idempotency_key")
    private String idempotencyKey;

    /** ADR-003 P4（设计文档 §14）：PERSONAL_PRACTICE / COURSE_ASSIGNMENT / EMPLOYEE_TRAINING /
     *  SKILL_ASSESSMENT / AUTHOR_PREVIEW。 */
    @Column(name = "usage_purpose", nullable = false)
    private String usagePurpose = "PERSONAL_PRACTICE";

    @Column(name = "assignment_id")
    private UUID assignmentId;

    @Column(name = "submission_id")
    private UUID submissionId;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "expires_at")
    private Instant expiresAt;

    /** M2: lease-warning 事件只发一次，重启不重复。 */
    @Column(name = "lease_warning_sent", nullable = false)
    private boolean leaseWarningSent;

    @Version
    @Column(name = "lock_version", nullable = false)
    private long lockVersion;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected TaskInstanceEntity() {
    }

    public TaskInstanceEntity(UUID id, UUID tenantId, String userId, UUID releaseId,
                              String status, String idempotencyKey) {
        this.id = id;
        this.tenantId = tenantId;
        this.userId = userId;
        this.releaseId = releaseId;
        this.status = status;
        this.idempotencyKey = idempotencyKey;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public String getUserId() { return userId; }
    public UUID getReleaseId() { return releaseId; }
    public UUID getSandboxId() { return sandboxId; }
    public String getStatus() { return status; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getCompletedAt() { return completedAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getCreatedAt() { return createdAt; }
    public boolean isLeaseWarningSent() { return leaseWarningSent; }
    public String getUsagePurpose() { return usagePurpose; }
    public UUID getAssignmentId() { return assignmentId; }
    public UUID getSubmissionId() { return submissionId; }

    /**
     * ADR-003 P4：绑定教学上下文（assignment/submission 必须与实例同租户，服务层保证）。
     * BE-001：一个实例只能绑定一个 Attempt——重复绑定同一 submission 是幂等重放（放行），
     * 绑定到不同 assignment/submission 说明实例复用越界，直接拒绝（非法状态，属服务端 bug）。
     */
    public void attachTeachingContext(String usagePurpose, UUID assignmentId, UUID submissionId) {
        if (this.submissionId != null && !this.submissionId.equals(submissionId)) {
            throw new IllegalStateException(
                    "Instance " + id + " already bound to submission " + this.submissionId);
        }
        if (this.assignmentId != null && !this.assignmentId.equals(assignmentId)) {
            throw new IllegalStateException(
                    "Instance " + id + " already bound to assignment " + this.assignmentId);
        }
        this.usagePurpose = usagePurpose;
        this.assignmentId = assignmentId;
        this.submissionId = submissionId;
        this.updatedAt = Instant.now();
    }

    public void setLeaseWarningSent(boolean leaseWarningSent) {
        this.leaseWarningSent = leaseWarningSent;
        this.updatedAt = Instant.now();
    }

    /** M2 续租：expiresAt 由 TaskRuntimeService 按平台策略封顶后写入。 */
    public void extendLease(Instant newExpiresAt) {
        this.expiresAt = newExpiresAt;
        this.updatedAt = Instant.now();
    }

    public void transitionTo(String newStatus) {
        this.status = newStatus;
        this.updatedAt = Instant.now();
    }

    public void markRunning(UUID sandboxId, Instant expiresAt) {
        transitionTo("RUNNING");
        this.sandboxId = sandboxId;
        this.startedAt = Instant.now();
        this.expiresAt = expiresAt;
    }

    public void markCompleted() {
        transitionTo("COMPLETED");
        this.completedAt = Instant.now();
    }
}
