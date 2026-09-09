package com.example.devsim.tenant.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * 组织归属变更历史（设计文档 §6.2）：只追加不更新既有行的归属内容——
 * 一次变更 = 旧行关窗（effective_to）+ 新行开窗，历史报表按时间窗还原。
 */
@Entity
@Table(name = "organization_membership_history")
public class OrgMembershipHistoryEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "membership_id", nullable = false)
    private UUID membershipId;

    @Column(name = "org_unit_id")
    private UUID orgUnitId;

    /** 档案的哪个归属字段：PRIMARY（员工/教师主属部门）/ ADMINISTRATIVE_CLASS（学生行政班） */
    @Column(nullable = false)
    private String field;

    @Column(name = "effective_from", nullable = false)
    private Instant effectiveFrom = Instant.now();

    @Column(name = "effective_to")
    private Instant effectiveTo;

    @Column(name = "change_reason")
    private String changeReason;

    @Column(name = "changed_by")
    private UUID changedBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    protected OrgMembershipHistoryEntity() {
    }

    public OrgMembershipHistoryEntity(UUID id, UUID tenantId, UUID membershipId, UUID orgUnitId,
                                      String field, String changeReason, UUID changedBy) {
        this.id = id;
        this.tenantId = tenantId;
        this.membershipId = membershipId;
        this.orgUnitId = orgUnitId;
        this.field = field;
        this.changeReason = changeReason;
        this.changedBy = changedBy;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getMembershipId() { return membershipId; }
    public UUID getOrgUnitId() { return orgUnitId; }
    public String getField() { return field; }
    public Instant getEffectiveFrom() { return effectiveFrom; }
    public Instant getEffectiveTo() { return effectiveTo; }

    public void close() {
        this.effectiveTo = Instant.now();
    }
}
