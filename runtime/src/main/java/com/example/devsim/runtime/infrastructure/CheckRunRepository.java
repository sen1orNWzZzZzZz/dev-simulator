package com.example.devsim.runtime.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface CheckRunRepository extends JpaRepository<CheckRunEntity, UUID> {

    /** commandId 幂等锚点：一次触发一行（uk_check_run_command）。 */
    Optional<CheckRunEntity> findByTaskInstanceIdAndCommandId(UUID taskInstanceId, String commandId);
}
