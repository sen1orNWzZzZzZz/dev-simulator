package com.example.devsim.learning.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface AssignmentRepository extends JpaRepository<AssignmentEntity, UUID> {

    List<AssignmentEntity> findByTenantIdAndOfferingIdOrderByCreatedAtDesc(UUID tenantId, UUID offeringId);
}
