package com.example.devsim.runtime.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CheckExecutionRepository extends JpaRepository<CheckExecutionEntity, UUID> {

    Optional<CheckExecutionEntity> findByTaskInstanceIdAndCommandId(UUID taskInstanceId, String commandId);

    List<CheckExecutionEntity> findByStepInstanceIdOrderByStartedAtDesc(UUID stepInstanceId);

    List<CheckExecutionEntity> findByTaskInstanceIdOrderByStartedAtDesc(UUID taskInstanceId);
}
