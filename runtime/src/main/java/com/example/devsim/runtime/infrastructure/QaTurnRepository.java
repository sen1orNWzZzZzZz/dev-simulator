package com.example.devsim.runtime.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface QaTurnRepository extends JpaRepository<QaTurnEntity, UUID> {

    /** commandId 幂等判定（终态重放直接返回原轮次）。 */
    Optional<QaTurnEntity> findByQaSessionIdAndCommandId(UUID qaSessionId, String commandId);

    /** 会话消息回放（按时间正序）。 */
    List<QaTurnEntity> findByQaSessionIdOrderByCreatedAtAsc(UUID qaSessionId);

    /** 活跃轮次探测（409 / 孤儿清理）；uk_qa_turn_active 保证至多一行。 */
    Optional<QaTurnEntity> findByQaSessionIdAndStatus(UUID qaSessionId, String status);
}
