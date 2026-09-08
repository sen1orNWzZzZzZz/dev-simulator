package com.example.devsim.sandbox.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/** Platform-side record of one sandbox and its exact resource manifest. */
@Entity
@Table(name = "sandbox_instance")
public class SandboxInstanceEntity {

    @Id
    private UUID id;

    /** ADR-003：冗余自父实例。 */
    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "task_instance_id", nullable = false, unique = true)
    private UUID taskInstanceId;

    @Column(nullable = false)
    private String provider;

    /** Provider-side handle, e.g. the workspace container name. */
    @Column(name = "external_ref")
    private String externalRef;

    /** REQUESTED / CREATING / READY / STOPPED / ERROR / DESTROYED */
    @Column(nullable = false)
    private String status;

    @Column(name = "lease_expires_at")
    private Instant leaseExpiresAt;

    @Column(name = "resource_manifest_json", columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    private String resourceManifestJson;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected SandboxInstanceEntity() {
    }

    public SandboxInstanceEntity(UUID id, UUID tenantId, UUID taskInstanceId, String provider, String status) {
        this.id = id;
        this.tenantId = tenantId;
        this.taskInstanceId = taskInstanceId;
        this.provider = provider;
        this.status = status;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getTaskInstanceId() { return taskInstanceId; }
    public String getProvider() { return provider; }
    public String getExternalRef() { return externalRef; }
    public String getStatus() { return status; }
    public Instant getLeaseExpiresAt() { return leaseExpiresAt; }

    /** M2 续租：仅更新租约到期时间。 */
    public void setLeaseExpiresAt(Instant leaseExpiresAt) {
        this.leaseExpiresAt = leaseExpiresAt;
    }
    public String getResourceManifestJson() { return resourceManifestJson; }

    public void markReady(String externalRef, String manifestJson, Instant leaseExpiresAt) {
        this.status = "READY";
        this.externalRef = externalRef;
        this.resourceManifestJson = manifestJson;
        this.leaseExpiresAt = leaseExpiresAt;
        this.updatedAt = Instant.now();
    }

    public void markStatus(String status) {
        this.status = status;
        this.updatedAt = Instant.now();
    }
}
