package com.example.devsim.tenant.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface TenantRepository extends JpaRepository<TenantEntity, UUID> {

    Optional<TenantEntity> findByCode(String code);

    Optional<TenantEntity> findByTypeAndOwnerUserId(String type, UUID ownerUserId);
}
