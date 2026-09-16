package com.example.devsim.learning.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** 提交（设计文档 §7 Submission）：首期每学员每作业一条（uk(assignment_id, user_id)）。 */
@Entity
@Table(name = "submission")
public class SubmissionEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "assignment_id", nullable = false)
    private UUID assignmentId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "task_instance_id")
    private UUID taskInstanceId;

    /** IN_PROGRESS / SUBMITTED / GRADED */
    @Column(nullable = false)
    private String status = "IN_PROGRESS";

    /** BE-001：迟交标记（dueAt 之后、lateUntil 之内提交）。 */
    @Column(name = "late", nullable = false)
    private boolean late;

    @Column(name = "submitted_at")
    private Instant submittedAt;

    @jakarta.persistence.Version
    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected SubmissionEntity() {
    }

    public SubmissionEntity(UUID id, UUID tenantId, UUID assignmentId, UUID userId) {
        this.id = id;
        this.tenantId = tenantId;
        this.assignmentId = assignmentId;
        this.userId = userId;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getAssignmentId() { return assignmentId; }
    public UUID getUserId() { return userId; }
    public UUID getTaskInstanceId() { return taskInstanceId; }
    public String getStatus() { return status; }
    public boolean isLate() { return late; }
    public Instant getSubmittedAt() { return submittedAt; }
    public long getVersion() { return version; }

    /**
     * 首次绑定实例。评审整改（BE-001）：已绑定不同实例时拒绝静默覆盖——
     * 历史 Attempt 的证据链经 instance.submission_id 保留，覆盖会让提交指向不明；
     * 旧实例回收后的新 Attempt 换绑必须走显式的 {@link #rebindInstance}。
     */
    public void attachInstance(UUID taskInstanceId) {
        if (this.taskInstanceId != null && !this.taskInstanceId.equals(taskInstanceId)) {
            throw new IllegalStateException("submission " + id + " already bound to instance "
                    + this.taskInstanceId + "; use rebindInstance for an explicit new attempt");
        }
        this.taskInstanceId = taskInstanceId;
        this.updatedAt = Instant.now();
    }

    /**
     * 显式换绑到新 Attempt 实例。调用方（TeachingService.startAssignment）须先校验
     * 旧实例已非活跃且新实例创建已通过 attemptLimit 计数校验，并记录审计。
     */
    public void rebindInstance(UUID taskInstanceId) {
        if (this.taskInstanceId == null) {
            throw new IllegalStateException("submission " + id
                    + " has no instance bound; use attachInstance");
        }
        this.taskInstanceId = taskInstanceId;
        this.updatedAt = Instant.now();
    }

    public void submit(boolean late) {
        this.status = "SUBMITTED";
        this.late = late;
        this.submittedAt = Instant.now();
        this.updatedAt = Instant.now();
    }

    public void markGraded() {
        this.status = "GRADED";
        this.updatedAt = Instant.now();
    }
}
