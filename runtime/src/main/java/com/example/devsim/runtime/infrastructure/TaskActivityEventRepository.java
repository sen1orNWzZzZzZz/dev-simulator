package com.example.devsim.runtime.infrastructure;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface TaskActivityEventRepository extends JpaRepository<TaskActivityEventEntity, UUID> {

    /** 时间线分页：实例内按单调 cursor 升序做 afterCursor 范围读取（ADR-002 D5）。 */
    List<TaskActivityEventEntity> findByTaskInstanceIdAndCursorGreaterThanOrderByCursorAsc(
            UUID taskInstanceId, long cursor, Limit limit);

    /**
     * 幂等入库：uk_activity_event(task_instance_id, event_id) 冲突时静默跳过。
     * 必须用原生 ON CONFLICT 而不是 save + catch DIVE——JPA 异常会把当前事务标为
     * rollback-only，毒化同批后续插入（shell 批量采集路径）。
     */
    @Modifying
    @Query(value = """
            insert into task_activity_event
                (id, tenant_id, task_instance_id, user_id, step_key, event_type, source, trust,
                 event_id, payload_json, occurred_at, ingested_at)
            values (:id, :tenantId, :taskInstanceId, :userId, :stepKey, :eventType, :source, :trust,
                    :eventId, cast(:payloadJson as jsonb), :occurredAt, now())
            on conflict (task_instance_id, event_id) do nothing
            """, nativeQuery = true)
    int insertIgnore(@Param("id") UUID id,
                     @Param("tenantId") UUID tenantId,
                     @Param("taskInstanceId") UUID taskInstanceId,
                     @Param("userId") String userId,
                     @Param("stepKey") String stepKey,
                     @Param("eventType") String eventType,
                     @Param("source") String source,
                     @Param("trust") String trust,
                     @Param("eventId") String eventId,
                     @Param("payloadJson") String payloadJson,
                     @Param("occurredAt") Instant occurredAt);
}
