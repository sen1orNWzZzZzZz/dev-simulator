package com.example.devsim.tenant.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/** Tenant：数据隔离、策略配置与计费边界（设计文档 §5.2）。类型只决定默认配置，功能由能力集控制。 */
@Entity
@Table(name = "tenant")
public class TenantEntity {

    @Id
    private UUID id;

    @Column(nullable = false, unique = true)
    private String code;

    @Column(nullable = false)
    private String name;

    /** PERSONAL / ENTERPRISE / EDUCATION */
    @Column(nullable = false)
    private String type;

    @Column(name = "owner_user_id")
    private UUID ownerUserId;

    /** PENDING / ACTIVE / SUSPENDED / CLOSED */
    @Column(nullable = false)
    private String status;

    @Column(nullable = false)
    private String edition = "COMMUNITY";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "settings_json", nullable = false)
    private String settingsJson = "{}";

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected TenantEntity() {
    }

    public TenantEntity(UUID id, String code, String name, String type, UUID ownerUserId) {
        this.id = id;
        this.code = code;
        this.name = name;
        this.type = type;
        this.ownerUserId = ownerUserId;
        this.status = "ACTIVE";
    }

    public UUID getId() { return id; }
    public String getCode() { return code; }
    public String getName() { return name; }
    public String getType() { return type; }
    public UUID getOwnerUserId() { return ownerUserId; }
    public String getStatus() { return status; }

    public void setStatus(String status) {
        this.status = status;
        this.updatedAt = Instant.now();
    }
}
