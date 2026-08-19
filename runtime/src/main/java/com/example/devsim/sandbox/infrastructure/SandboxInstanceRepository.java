package com.example.devsim.sandbox.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface SandboxInstanceRepository extends JpaRepository<SandboxInstanceEntity, UUID> {

    Optional<SandboxInstanceEntity> findByTaskInstanceId(UUID taskInstanceId);
}
