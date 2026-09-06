package com.example.devsim.tenant.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/** 角色定义（设计文档 §5.4）：tenant_id 为空为平台内置角色；首期固定内置，不做自定义编辑器。 */
@Entity
@Table(name = "role")
public class RoleEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id")
    private UUID tenantId;

    @Column(nullable = false)
    private String code;

    @Column(nullable = false)
    private String name;

    /** PLATFORM / TENANT / RESOURCE */
    @Column(nullable = false)
    private String level;

    /** 权限枚举字符串数组，如 ["TASK_LAUNCH","GRADE"] */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "permissions_json", nullable = false)
    private String permissionsJson = "[]";

    @Column(name = "built_in", nullable = false)
    private boolean builtIn;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    protected RoleEntity() {
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public String getCode() { return code; }
    public String getName() { return name; }
    public String getLevel() { return level; }
    public String getPermissionsJson() { return permissionsJson; }
    public boolean isBuiltIn() { return builtIn; }
}
