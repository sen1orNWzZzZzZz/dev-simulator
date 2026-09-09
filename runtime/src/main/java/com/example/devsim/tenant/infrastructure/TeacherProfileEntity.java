package com.example.devsim.tenant.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/** 教师档案（设计文档 §6.4）：不自动授予课程权限，课程角色随阶段 D 的 offering_member 表达。 */
@Entity
@Table(name = "teacher_profile")
public class TeacherProfileEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "membership_id", nullable = false, unique = true)
    private UUID membershipId;

    @Column(name = "teacher_no", nullable = false)
    private String teacherNo;

    @Column(name = "primary_org_unit_id")
    private UUID primaryOrgUnitId;

    private String title;

    @Column(name = "employment_type")
    private String employmentType;

    /** ACTIVE / INACTIVE */
    @Column(nullable = false)
    private String status = "ACTIVE";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "attributes_json", nullable = false)
    private String attributesJson = "{}";

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected TeacherProfileEntity() {
    }

    public TeacherProfileEntity(UUID id, UUID tenantId, UUID membershipId, String teacherNo,
                                UUID primaryOrgUnitId, String title, String employmentType) {
        this.id = id;
        this.tenantId = tenantId;
        this.membershipId = membershipId;
        this.teacherNo = teacherNo;
        this.primaryOrgUnitId = primaryOrgUnitId;
        this.title = title;
        this.employmentType = employmentType;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getMembershipId() { return membershipId; }
    public String getTeacherNo() { return teacherNo; }
    public UUID getPrimaryOrgUnitId() { return primaryOrgUnitId; }
    public String getTitle() { return title; }
    public String getEmploymentType() { return employmentType; }
    public String getStatus() { return status; }
    public String getAttributesJson() { return attributesJson; }

    public void update(String title, String employmentType, String attributesJson) {
        this.title = title;
        this.employmentType = employmentType;
        if (attributesJson != null) {
            this.attributesJson = attributesJson;
        }
        this.updatedAt = Instant.now();
    }

    public void moveToOrgUnit(UUID orgUnitId) {
        this.primaryOrgUnitId = orgUnitId;
        this.updatedAt = Instant.now();
    }

    public void setStatus(String status) {
        this.status = status;
        this.updatedAt = Instant.now();
    }
}
