package com.example.devsim.tenant.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;
import java.util.Objects;

/** 租户能力开关（设计文档 §4.2）：运行期功能以此表为准，租户类型只决定默认集。 */
@Entity
@Table(name = "tenant_capability")
@IdClass(TenantCapabilityEntity.PK.class)
public class TenantCapabilityEntity {

    @Id
    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Id
    @Column(name = "capability", nullable = false)
    private String capability;

    @Column(name = "granted_at", nullable = false)
    private Instant grantedAt = Instant.now();

    protected TenantCapabilityEntity() {
    }

    public TenantCapabilityEntity(UUID tenantId, String capability) {
        this.tenantId = tenantId;
        this.capability = capability;
    }

    public UUID getTenantId() { return tenantId; }
    public String getCapability() { return capability; }

    public static class PK implements Serializable {
        private UUID tenantId;
        private String capability;

        public PK() {
        }

        public PK(UUID tenantId, String capability) {
            this.tenantId = tenantId;
            this.capability = capability;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof PK other)) return false;
            return Objects.equals(tenantId, other.tenantId) && Objects.equals(capability, other.capability);
        }

        @Override
        public int hashCode() {
            return Objects.hash(tenantId, capability);
        }
    }
}
