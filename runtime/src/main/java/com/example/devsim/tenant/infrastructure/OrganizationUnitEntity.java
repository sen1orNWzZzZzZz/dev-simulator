package com.example.devsim.tenant.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** 通用组织树（设计文档 §5.5）：企业/学校复用。P1 仅建表，管理功能随阶段 C 落地。 */
@Entity
@Table(name = "organization_unit")
public class OrganizationUnitEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "parent_id")
    private UUID parentId;

    /** 企业：COMPANY/DIVISION/DEPARTMENT/TEAM/PROJECT_GROUP；学校：SCHOOL/CAMPUS/COLLEGE/MAJOR/... */
    @Column(nullable = false)
    private String type;

    @Column(nullable = false)
    private String code;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String path;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    /** ACTIVE / INACTIVE */
    @Column(nullable = false)
    private String status = "ACTIVE";

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected OrganizationUnitEntity() {
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getParentId() { return parentId; }
    public String getType() { return type; }
    public String getCode() { return code; }
    public String getName() { return name; }
    public String getPath() { return path; }
}
