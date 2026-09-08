package com.example.devsim.task.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/**
 * One audit row per review action (docs §9.1 评审流可审计).
 * action: IMPORT / SUBMIT / AUTO_TEST_PASS / AUTO_TEST_FAIL / APPROVE / REJECT / DEPRECATE / ARCHIVE.
 */
@Entity
@Table(name = "task_review")
public class TaskReviewEntity {

    @Id
    private UUID id;

    /** ADR-003：与所属 release 同租户。 */
    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "release_id", nullable = false)
    private UUID releaseId;

    @Column(nullable = false)
    private String action;

    @Column(nullable = false)
    private String actor;

    @Column(name = "from_status", nullable = false)
    private String fromStatus;

    @Column(name = "to_status", nullable = false)
    private String toStatus;

    @Column(length = 1024)
    private String comment;

    @Column(name = "report_json", columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    private String reportJson;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    protected TaskReviewEntity() {
    }

    public TaskReviewEntity(UUID id, UUID tenantId, UUID releaseId, String action, String actor,
                            String fromStatus, String toStatus, String comment, String reportJson) {
        this.id = id;
        this.tenantId = tenantId;
        this.releaseId = releaseId;
        this.action = action;
        this.actor = actor;
        this.fromStatus = fromStatus;
        this.toStatus = toStatus;
        this.comment = comment;
        this.reportJson = reportJson;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getReleaseId() { return releaseId; }
    public String getAction() { return action; }
    public String getActor() { return actor; }
    public String getFromStatus() { return fromStatus; }
    public String getToStatus() { return toStatus; }
    public String getComment() { return comment; }
    public String getReportJson() { return reportJson; }
    public Instant getCreatedAt() { return createdAt; }
}
