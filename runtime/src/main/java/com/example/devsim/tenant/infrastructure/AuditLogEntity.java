package com.example.devsim.tenant.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** 管理操作审计（设计文档 §15）：append-only；敏感字段不得写入 before/after 正文。 */
@Entity
@Table(name = "audit_log")
public class AuditLogEntity {

    @Id
    private UUID id;

    @Column(name = "actor_user_id")
    private UUID actorUserId;

    @Column(name = "actor_membership_id")
    private UUID actorMembershipId;

    @Column(name = "tenant_id")
    private UUID tenantId;

    @Column(nullable = false)
    private String action;

    @Column(name = "resource_type", nullable = false)
    private String resourceType;

    @Column(name = "resource_id")
    private String resourceId;

    @Column(name = "before_summary")
    private String beforeSummary;

    @Column(name = "after_summary")
    private String afterSummary;

    @Column
    private String reason;

    @Column(name = "request_id")
    private String requestId;

    @Column(name = "ip_address")
    private String ipAddress;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt = Instant.now();

    protected AuditLogEntity() {
    }

    public AuditLogEntity(UUID id, UUID actorUserId, UUID actorMembershipId, UUID tenantId,
                          String action, String resourceType, String resourceId,
                          String beforeSummary, String afterSummary, String reason,
                          String requestId, String ipAddress) {
        this.id = id;
        this.actorUserId = actorUserId;
        this.actorMembershipId = actorMembershipId;
        this.tenantId = tenantId;
        this.action = action;
        this.resourceType = resourceType;
        this.resourceId = resourceId;
        this.beforeSummary = beforeSummary;
        this.afterSummary = afterSummary;
        this.reason = reason;
        this.requestId = requestId;
        this.ipAddress = ipAddress;
    }

    public UUID getId() { return id; }
}
