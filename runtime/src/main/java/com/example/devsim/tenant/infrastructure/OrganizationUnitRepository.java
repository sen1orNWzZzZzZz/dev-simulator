package com.example.devsim.tenant.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface OrganizationUnitRepository extends JpaRepository<OrganizationUnitEntity, UUID> {

    List<OrganizationUnitEntity> findByTenantIdOrderByPath(UUID tenantId);
}
