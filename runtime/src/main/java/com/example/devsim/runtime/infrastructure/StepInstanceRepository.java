package com.example.devsim.runtime.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface StepInstanceRepository extends JpaRepository<StepInstanceEntity, UUID> {

    List<StepInstanceEntity> findByTaskInstanceId(UUID taskInstanceId);

    Optional<StepInstanceEntity> findByTaskInstanceIdAndStepKey(UUID taskInstanceId, String stepKey);
}
