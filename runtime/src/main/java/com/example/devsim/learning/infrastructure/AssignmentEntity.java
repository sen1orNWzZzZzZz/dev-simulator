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

    /** BE-001：开放时间（null = 立即可用）；服务端 Clock 判定，客户端时间不参与授权。 */
    @Column(name = "available_at")
    private Instant availableAt;

    @Column(name = "due_at")
    private Instant dueAt;

    /** BE-001：迟交截止（不得早于 dueAt，V13 CHECK 兜底）；null = 截止即关闭。 */
    @Column(name = "late_until")
    private Instant lateUntil;

    /** BE-001：每学员尝试上限（首期每学员每作业一条提交，默认 1）。 */
    @Column(name = "attempt_limit", nullable = false)
    private int attemptLimit = 1;

    /** BE-001：REQUIRE_COMPLETED（默认，实例 COMPLETED 才可提交）/ ALLOW_INCOMPLETE（显式例外）。 */
    @Column(name = "submit_policy", nullable = false)
    private String submitPolicy = "REQUIRE_COMPLETED";

    @Column(name = "max_score", nullable = false)
    private int maxScore = 100;

    /** DRAFT / PUBLISHED / CLOSED */
    @Column(nullable = false)
    private String status = "DRAFT";

    @jakarta.persistence.Version
    @Column(name = "version", nullable = false)
    private long version;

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

    /** BE-001 完整构造：含开放/迟交/尝试/提交策略。 */
    public AssignmentEntity(UUID id, UUID tenantId, UUID offeringId, String title, UUID releaseId,
                            String instructions, Instant availableAt, Instant dueAt, Instant lateUntil,
                            int maxScore, Integer attemptLimit, String submitPolicy, UUID createdBy) {
        this(id, tenantId, offeringId, title, releaseId, instructions, dueAt, maxScore, createdBy);
        this.availableAt = availableAt;
        this.lateUntil = lateUntil;
        if (attemptLimit != null) {
            this.attemptLimit = attemptLimit;
        }
        if (submitPolicy != null && !submitPolicy.isBlank()) {
            this.submitPolicy = submitPolicy;
        }
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getOfferingId() { return offeringId; }
    public String getTitle() { return title; }
    public UUID getReleaseId() { return releaseId; }
    public String getInstructions() { return instructions; }
    public Instant getAvailableAt() { return availableAt; }
    public Instant getDueAt() { return dueAt; }
    public Instant getLateUntil() { return lateUntil; }
    public int getAttemptLimit() { return attemptLimit; }
    public String getSubmitPolicy() { return submitPolicy; }
    public int getMaxScore() { return maxScore; }
    public String getStatus() { return status; }
    public long getVersion() { return version; }

    public void publish() {
        this.status = "PUBLISHED";
        this.updatedAt = Instant.now();
    }

    public void close() {
        this.status = "CLOSED";
        this.updatedAt = Instant.now();
    }
}
