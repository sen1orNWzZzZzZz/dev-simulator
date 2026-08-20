package com.example.devsim.runtime.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CheckExecutionRepository extends JpaRepository<CheckExecutionEntity, UUID> {

    /** 一次触发对应多行（每个 check 一行）；按开始时间正序返回，便于重放时还原顺序。 */
    List<CheckExecutionEntity> findByTaskInstanceIdAndCommandIdOrderByStartedAtAsc(
            UUID taskInstanceId, String commandId);

    List<CheckExecutionEntity> findByStepInstanceIdOrderByStartedAtDesc(UUID stepInstanceId);

    List<CheckExecutionEntity> findByTaskInstanceIdOrderByStartedAtDesc(UUID taskInstanceId);
}
