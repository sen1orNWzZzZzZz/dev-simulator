package com.example.devsim.tenant.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RoleRepository extends JpaRepository<RoleEntity, UUID> {

    /** 平台内置角色（tenant_id 为空）。 */
    Optional<RoleEntity> findByTenantIdIsNullAndCode(String code);

    List<RoleEntity> findByTenantIdIsNull();
}
