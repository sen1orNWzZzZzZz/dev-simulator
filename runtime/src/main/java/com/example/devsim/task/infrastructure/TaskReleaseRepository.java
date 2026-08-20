package com.example.devsim.task.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TaskReleaseRepository extends JpaRepository<TaskReleaseEntity, UUID> {

    Optional<TaskReleaseEntity> findByDigest(String digest);

    Optional<TaskReleaseEntity> findByTaskDefinitionIdAndVersion(UUID taskDefinitionId, String version);

    List<TaskReleaseEntity> findByStatusOrderByPublishedAtDesc(String status);

    List<TaskReleaseEntity> findByTaskDefinitionIdOrderByCreatedAtDesc(UUID taskDefinitionId);
}
