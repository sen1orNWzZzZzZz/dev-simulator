package com.example.devsim.tenant.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** 企业员工档案（设计文档 §6.2）：(tenant_id, employee_no) 唯一；离职停用成员关系但保留历史。 */
@Entity
@Table(name = "employee_profile")
public class EmployeeProfileEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "membership_id", nullable = false, unique = true)
    private UUID membershipId;

    @Column(name = "employee_no", nullable = false)
    private String employeeNo;

    @Column(name = "primary_org_unit_id")
    private UUID primaryOrgUnitId;

    private String position;

    @Column(name = "job_level")
    private String jobLevel;

    /** ACTIVE / ON_LEAVE / LEFT */
    @Column(name = "employment_status", nullable = false)
    private String employmentStatus = "ACTIVE";

    @Column(name = "joined_on")
    private LocalDate joinedOn;

    @Column(name = "left_on")
    private LocalDate leftOn;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "attributes_json", nullable = false)
    private String attributesJson = "{}";

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected EmployeeProfileEntity() {
    }

    public EmployeeProfileEntity(UUID id, UUID tenantId, UUID membershipId, String employeeNo,
                                 UUID primaryOrgUnitId, String position, String jobLevel) {
        this.id = id;
        this.tenantId = tenantId;
        this.membershipId = membershipId;
        this.employeeNo = employeeNo;
        this.primaryOrgUnitId = primaryOrgUnitId;
        this.position = position;
        this.jobLevel = jobLevel;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getMembershipId() { return membershipId; }
    public String getEmployeeNo() { return employeeNo; }
    public UUID getPrimaryOrgUnitId() { return primaryOrgUnitId; }
    public String getPosition() { return position; }
    public String getJobLevel() { return jobLevel; }
    public String getEmploymentStatus() { return employmentStatus; }
    public LocalDate getJoinedOn() { return joinedOn; }
    public LocalDate getLeftOn() { return leftOn; }
    public String getAttributesJson() { return attributesJson; }

    public void update(String position, String jobLevel, String attributesJson) {
        this.position = position;
        this.jobLevel = jobLevel;
        if (attributesJson != null) {
            this.attributesJson = attributesJson;
        }
        this.updatedAt = Instant.now();
    }

    /** 转部门：只改当前归属；历史由 organization_membership_history 承载。 */
    public void moveToOrgUnit(UUID orgUnitId) {
        this.primaryOrgUnitId = orgUnitId;
        this.updatedAt = Instant.now();
    }

    public void markLeft(LocalDate leftOn) {
        this.employmentStatus = "LEFT";
        this.leftOn = leftOn;
        this.updatedAt = Instant.now();
    }

    public void setEmploymentStatus(String status) {
        this.employmentStatus = status;
        this.updatedAt = Instant.now();
    }
}
