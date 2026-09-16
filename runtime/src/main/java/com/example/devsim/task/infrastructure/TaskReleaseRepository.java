package com.example.devsim.task.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TaskReleaseRepository extends JpaRepository<TaskReleaseEntity, UUID> {

    /** 历史全局 digest 查询已退役（BE-003：release 去重边界为租户内，见下方方法）。 */
    Optional<TaskReleaseEntity> findByDigest(String digest);

    /** BE-003：同租户内按全包 digest 去重；不同租户各自持有独立 release。 */
    Optional<TaskReleaseEntity> findByTenantIdAndPackageDigest(UUID tenantId, String packageDigest);

    Optional<TaskReleaseEntity> findByTaskDefinitionIdAndVersion(UUID taskDefinitionId, String version);

    List<TaskReleaseEntity> findByStatusOrderByPublishedAtDesc(String status);

    /** ADR-003 目录可见性：平台租户（公共任务）+ 当前租户。 */
    List<TaskReleaseEntity> findByStatusAndTenantIdInOrderByPublishedAtDesc(
            String status, List<UUID> tenantIds);

    List<TaskReleaseEntity> findByTaskDefinitionIdOrderByCreatedAtDesc(UUID taskDefinitionId);
}
