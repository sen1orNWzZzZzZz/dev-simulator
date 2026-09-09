package com.example.devsim.learning.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** 作业/考核任务（设计文档 §7 Assignment）：绑定 task_release，PUBLISHED 后学员可见可启动。 */
@Entity
@Table(name = "assignment")
public class AssignmentEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "offering_id", nullable = false)
    private UUID offeringId;

    @Column(nullable = false)
    private String title;

    @Column(name = "release_id", nullable = false)
    private UUID releaseId;

    private String instructions;

    @Column(name = "due_at")
    private Instant dueAt;

    @Column(name = "max_score", nullable = false)
    private int maxScore = 100;

    /** DRAFT / PUBLISHED / CLOSED */
    @Column(nullable = false)
    private String status = "DRAFT";

    @Column(name = "created_by")
    private UUID createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected AssignmentEntity() {
    }

    public AssignmentEntity(UUID id, UUID tenantId, UUID offeringId, String title, UUID releaseId,
                            String instructions, Instant dueAt, int maxScore, UUID createdBy) {
        this.id = id;
        this.tenantId = tenantId;
        this.offeringId = offeringId;
        this.title = title;
        this.releaseId = releaseId;
        this.instructions = instructions;
        this.dueAt = dueAt;
        this.maxScore = maxScore;
        this.createdBy = createdBy;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getOfferingId() { return offeringId; }
    public String getTitle() { return title; }
    public UUID getReleaseId() { return releaseId; }
    public String getInstructions() { return instructions; }
    public Instant getDueAt() { return dueAt; }
    public int getMaxScore() { return maxScore; }
    public String getStatus() { return status; }

    public void publish() {
        this.status = "PUBLISHED";
        this.updatedAt = Instant.now();
    }

    public void close() {
        this.status = "CLOSED";
        this.updatedAt = Instant.now();
    }
}
