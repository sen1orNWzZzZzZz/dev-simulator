package com.example.devsim.learning.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface LearningProgramRepository extends JpaRepository<LearningProgramEntity, UUID> {

    List<LearningProgramEntity> findByTenantIdOrderByCreatedAtDesc(UUID tenantId);

    Optional<LearningProgramEntity> findByTenantIdAndCode(UUID tenantId, String code);
}
