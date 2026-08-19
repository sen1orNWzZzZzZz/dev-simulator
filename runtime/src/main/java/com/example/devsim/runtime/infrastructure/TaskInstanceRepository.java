package com.example.devsim.runtime.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TaskInstanceRepository extends JpaRepository<TaskInstanceEntity, UUID> {

    Optional<TaskInstanceEntity> findByUserIdAndIdempotencyKey(String userId, String idempotencyKey);

    List<TaskInstanceEntity> findByUserIdAndStatusIn(String userId, List<String> statuses);
}
