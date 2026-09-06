package com.example.devsim.tenant.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** 租户成员关系（设计文档 §5.3）：表达归属，不直接承担权限；退出/毕业保留历史，不物理删除。 */
@Entity
@Table(name = "tenant_membership")
public class MembershipEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    /** INDIVIDUAL / EMPLOYEE / STUDENT / TEACHER / EXTERNAL */
    @Column(name = "member_type", nullable = false)
    private String memberType;

    /** INVITED / ACTIVE / SUSPENDED / LEFT */
    @Column(nullable = false)
    private String status;

    @Column(name = "invited_by")
    private UUID invitedBy;

    @Column(name = "joined_at")
    private Instant joinedAt;

    @Column(name = "left_at")
    private Instant leftAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected MembershipEntity() {
    }

    public MembershipEntity(UUID id, UUID tenantId, UUID userId, String memberType, String status) {
        this.id = id;
        this.tenantId = tenantId;
        this.userId = userId;
        this.memberType = memberType;
        this.status = status;
        this.joinedAt = "ACTIVE".equals(status) ? Instant.now() : null;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getUserId() { return userId; }
    public String getMemberType() { return memberType; }
    public String getStatus() { return status; }

    public void setStatus(String status) {
        this.status = status;
        if ("LEFT".equals(status)) {
            this.leftAt = Instant.now();
        }
        this.updatedAt = Instant.now();
    }
}
