package com.example.devsim.tenant.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface TenantCapabilityRepository
        extends JpaRepository<TenantCapabilityEntity, TenantCapabilityEntity.PK> {

    List<TenantCapabilityEntity> findByTenantId(UUID tenantId);
}
