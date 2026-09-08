package com.example.devsim.task.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TaskDefinitionRepository extends JpaRepository<TaskDefinitionEntity, UUID> {

    /** ADR-003：task_key 租户内唯一（uk: tenant_id + task_key）。 */
    Optional<TaskDefinitionEntity> findByTenantIdAndTaskKey(UUID tenantId, String taskKey);

    /** 管理端定义列表：平台租户 + 当前租户可见。 */
    List<TaskDefinitionEntity> findByTenantIdIn(List<UUID> tenantIds);
}
