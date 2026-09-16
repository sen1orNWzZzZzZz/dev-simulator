package com.example.devsim.learning.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** 成绩（设计文档 §7 Grade）：每个提交一条；修改已发布成绩必须审计（§15）。 */
@Entity
@Table(name = "grade")
public class GradeEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "submission_id", nullable = false, unique = true)
    private UUID submissionId;

    @Column(nullable = false)
    private BigDecimal score;

    @Column(name = "grader_user_id")
    private UUID graderUserId;

    private String comment;

    @Column(name = "graded_at", nullable = false)
    private Instant gradedAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    @jakarta.persistence.Version
    @Column(name = "version", nullable = false)
    private long version;

    protected GradeEntity() {
    }

    public GradeEntity(UUID id, UUID tenantId, UUID submissionId, BigDecimal score,
                       UUID graderUserId, String comment) {
        this.id = id;
        this.tenantId = tenantId;
        this.submissionId = submissionId;
        this.score = score;
        this.graderUserId = graderUserId;
        this.comment = comment;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getSubmissionId() { return submissionId; }
    public BigDecimal getScore() { return score; }
    public UUID getGraderUserId() { return graderUserId; }
    public String getComment() { return comment; }
    public Instant getGradedAt() { return gradedAt; }

    /** 修改已发布成绩（审计由服务层落 GRADE_MODIFY）。 */
    public void revise(BigDecimal score, UUID graderUserId, String comment) {
        this.score = score;
        this.graderUserId = graderUserId;
        this.comment = comment;
        this.updatedAt = Instant.now();
    }
}
