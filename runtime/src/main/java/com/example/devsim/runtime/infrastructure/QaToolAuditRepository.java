package com.example.devsim.runtime.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface QaToolAuditRepository extends JpaRepository<QaToolAuditEntity, UUID> {

    /** 一轮答疑的全部工具调用（审计回放）。 */
    List<QaToolAuditEntity> findByQaTurnIdOrderByCreatedAtAsc(UUID qaTurnId);
}
