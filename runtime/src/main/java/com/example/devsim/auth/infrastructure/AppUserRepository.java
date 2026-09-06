package com.example.devsim.auth.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface AppUserRepository extends JpaRepository<AppUserEntity, UUID> {

    Optional<AppUserEntity> findByUsername(String username);

    /** ADR-003 §19-2：邮箱平台全局唯一。 */
    Optional<AppUserEntity> findByEmail(String email);
}
