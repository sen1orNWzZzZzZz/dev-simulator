package com.example.devsim.learning.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SubmissionRepository extends JpaRepository<SubmissionEntity, UUID> {

    Optional<SubmissionEntity> findByAssignmentIdAndUserId(UUID assignmentId, UUID userId);

    List<SubmissionEntity> findByTenantIdAndAssignmentId(UUID tenantId, UUID assignmentId);

    List<SubmissionEntity> findByTenantIdAndUserId(UUID tenantId, UUID userId);
}
