package com.example.devsim.learning.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface GradeRepository extends JpaRepository<GradeEntity, UUID> {

    Optional<GradeEntity> findBySubmissionId(UUID submissionId);
}
