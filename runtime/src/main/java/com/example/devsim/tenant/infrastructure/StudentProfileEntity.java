package com.example.devsim.tenant.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/** 学生档案（设计文档 §6.3）：行政班归属与课程教学班成员分开；毕业不删历史。 */
@Entity
@Table(name = "student_profile")
public class StudentProfileEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "membership_id", nullable = false, unique = true)
    private UUID membershipId;

    @Column(name = "student_no", nullable = false)
    private String studentNo;

    @Column(name = "college_org_unit_id")
    private UUID collegeOrgUnitId;

    @Column(name = "major_org_unit_id")
    private UUID majorOrgUnitId;

    @Column(name = "administrative_class_id")
    private UUID administrativeClassId;

    @Column(name = "enrollment_year")
    private Integer enrollmentYear;

    @Column(name = "education_level")
    private String educationLevel;

    /** ACTIVE / SUSPENDED / GRADUATED / LEFT */
    @Column(name = "student_status", nullable = false)
    private String studentStatus = "ACTIVE";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "attributes_json", nullable = false)
    private String attributesJson = "{}";

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected StudentProfileEntity() {
    }

    public StudentProfileEntity(UUID id, UUID tenantId, UUID membershipId, String studentNo,
                                UUID collegeOrgUnitId, UUID majorOrgUnitId, UUID administrativeClassId,
                                Integer enrollmentYear, String educationLevel) {
        this.id = id;
        this.tenantId = tenantId;
        this.membershipId = membershipId;
        this.studentNo = studentNo;
        this.collegeOrgUnitId = collegeOrgUnitId;
        this.majorOrgUnitId = majorOrgUnitId;
        this.administrativeClassId = administrativeClassId;
        this.enrollmentYear = enrollmentYear;
        this.educationLevel = educationLevel;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getMembershipId() { return membershipId; }
    public String getStudentNo() { return studentNo; }
    public UUID getCollegeOrgUnitId() { return collegeOrgUnitId; }
    public UUID getMajorOrgUnitId() { return majorOrgUnitId; }
    public UUID getAdministrativeClassId() { return administrativeClassId; }
    public Integer getEnrollmentYear() { return enrollmentYear; }
    public String getEducationLevel() { return educationLevel; }
    public String getStudentStatus() { return studentStatus; }
    public String getAttributesJson() { return attributesJson; }

    public void update(UUID collegeOrgUnitId, UUID majorOrgUnitId, Integer enrollmentYear,
                       String educationLevel, String attributesJson) {
        this.collegeOrgUnitId = collegeOrgUnitId;
        this.majorOrgUnitId = majorOrgUnitId;
        this.enrollmentYear = enrollmentYear;
        this.educationLevel = educationLevel;
        if (attributesJson != null) {
            this.attributesJson = attributesJson;
        }
        this.updatedAt = Instant.now();
    }

    /** 转班：只改当前行政班；历史由 organization_membership_history 承载。 */
    public void moveToClass(UUID administrativeClassId) {
        this.administrativeClassId = administrativeClassId;
        this.updatedAt = Instant.now();
    }

    public void markGraduated() {
        this.studentStatus = "GRADUATED";
        this.updatedAt = Instant.now();
    }

    public void setStudentStatus(String status) {
        this.studentStatus = status;
        this.updatedAt = Instant.now();
    }
}
