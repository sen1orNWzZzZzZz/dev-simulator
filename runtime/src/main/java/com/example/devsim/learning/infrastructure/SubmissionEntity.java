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

    @Column(name = "submitted_at")
    private Instant submittedAt;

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
    public Instant getSubmittedAt() { return submittedAt; }

    public void attachInstance(UUID taskInstanceId) {
        this.taskInstanceId = taskInstanceId;
        this.updatedAt = Instant.now();
    }

    public void submit() {
        this.status = "SUBMITTED";
        this.submittedAt = Instant.now();
        this.updatedAt = Instant.now();
    }

    public void markGraded() {
        this.status = "GRADED";
        this.updatedAt = Instant.now();
    }
}
