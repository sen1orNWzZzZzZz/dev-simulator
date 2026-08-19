package com.example.devsim.task.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface TaskDefinitionRepository extends JpaRepository<TaskDefinitionEntity, UUID> {

    Optional<TaskDefinitionEntity> findByTaskKey(String taskKey);
}
