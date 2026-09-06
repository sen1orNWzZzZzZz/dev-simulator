package com.example.devsim.tenant.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** 成员角色授予（设计文档 §5.4）：scope 限定作用域，TENANT 作用域 scope_id 为空。 */
@Entity
@Table(name = "membership_role")
public class MembershipRoleEntity {

    @Id
    private UUID id;

    @Column(name = "membership_id", nullable = false)
    private UUID membershipId;

    @Column(name = "role_id", nullable = false)
    private UUID roleId;

    /** TENANT / ORG_UNIT / COURSE / OFFERING / ASSIGNMENT / TASK_LIBRARY */
    @Column(name = "scope_type", nullable = false)
    private String scopeType;

    @Column(name = "scope_id")
    private UUID scopeId;

    @Column(name = "granted_by")
    private UUID grantedBy;

    @Column(name = "starts_at")
    private Instant startsAt;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    protected MembershipRoleEntity() {
    }

    public MembershipRoleEntity(UUID id, UUID membershipId, UUID roleId, String scopeType,
                                UUID scopeId, UUID grantedBy) {
        this.id = id;
        this.membershipId = membershipId;
        this.roleId = roleId;
        this.scopeType = scopeType;
        this.scopeId = scopeId;
        this.grantedBy = grantedBy;
    }

    public UUID getId() { return id; }
    public UUID getMembershipId() { return membershipId; }
    public UUID getRoleId() { return roleId; }
    public String getScopeType() { return scopeType; }
    public UUID getScopeId() { return scopeId; }
    public Instant getStartsAt() { return startsAt; }
    public Instant getExpiresAt() { return expiresAt; }
}
