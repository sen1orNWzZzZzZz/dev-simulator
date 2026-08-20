package com.example.devsim.shared.outbox;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface OutboxEventRepository extends JpaRepository<OutboxEventEntity, UUID> {

    /** M2 实例观察：按聚合查时间线（创建即有序）。 */
    java.util.List<OutboxEventEntity> findByAggregateTypeAndAggregateIdOrderByOccurredAtAsc(
            String aggregateType, UUID aggregateId);
}
