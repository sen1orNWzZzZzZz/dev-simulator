package com.example.devsim.task.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TaskReleaseRepository extends JpaRepository<TaskReleaseEntity, UUID> {

    Optional<TaskReleaseEntity> findByDigest(String digest);

    Optional<TaskReleaseEntity> findByTaskDefinitionIdAndVersion(UUID taskDefinitionId, String version);

    List<TaskReleaseEntity> findByStatusOrderByPublishedAtDesc(String status);

    /** ADR-003 目录可见性：平台租户（公共任务）+ 当前租户。 */
    List<TaskReleaseEntity> findByStatusAndTenantIdInOrderByPublishedAtDesc(
            String status, List<UUID> tenantIds);

    List<TaskReleaseEntity> findByTaskDefinitionIdOrderByCreatedAtDesc(UUID taskDefinitionId);
}
