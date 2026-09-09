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

    /** 邀请流（ADR-003 P3）：接受邀请的令牌；接受后置空并落 activated_at。 */
    @Column(name = "invite_token")
    private String inviteToken;

    @Column(name = "invited_at")
    private Instant invitedAt;

    @Column(name = "activated_at")
    private Instant activatedAt;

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
    public UUID getInvitedBy() { return invitedBy; }
    public String getInviteToken() { return inviteToken; }
    public Instant getJoinedAt() { return joinedAt; }

    /** 置为邀请中：INVITED + 令牌；被邀请人接受前无法解析该工作空间（resolveContext 要 ACTIVE）。 */
    public void markInvited(String token, UUID invitedByUserId) {
        this.status = "INVITED";
        this.inviteToken = token;
        this.invitedBy = invitedByUserId;
        this.invitedAt = Instant.now();
        this.joinedAt = null;
        this.updatedAt = Instant.now();
    }

    /** 接受邀请：INVITED → ACTIVE，令牌一次性作废。 */
    public void acceptInvitation() {
        if (!"INVITED".equals(status)) {
            throw new IllegalStateException("membership not in INVITED: " + status);
        }
        this.status = "ACTIVE";
        this.inviteToken = null;
        this.activatedAt = Instant.now();
        this.joinedAt = Instant.now();
        this.updatedAt = Instant.now();
    }

    public void setStatus(String status) {
        this.status = status;
        if ("LEFT".equals(status)) {
            this.leftAt = Instant.now();
        }
        this.updatedAt = Instant.now();
    }
}
