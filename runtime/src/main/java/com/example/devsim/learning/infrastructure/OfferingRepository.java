package com.example.devsim.learning.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface OfferingRepository extends JpaRepository<OfferingEntity, UUID> {

    List<OfferingEntity> findByTenantIdAndProgramIdOrderByCreatedAtDesc(UUID tenantId, UUID programId);

    List<OfferingEntity> findByTenantId(UUID tenantId);
}
