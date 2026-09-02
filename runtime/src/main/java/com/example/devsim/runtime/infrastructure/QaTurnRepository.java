package com.example.devsim.runtime.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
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

    /** scoped token 解析（hash 唯一索引；ADR-002 P3）。 */
    Optional<QaTurnEntity> findByScopedTokenHash(String scopedTokenHash);

    /** 启动恢复扫描（ADR-002 P5）：全部指定状态轮次（正常仅 RUNNING 有量级意义）。 */
    List<QaTurnEntity> findByStatus(String status);

    /** 超时清扫（ADR-002 P5）：超龄 RUNNING 轮次。 */
    List<QaTurnEntity> findByStatusAndCreatedAtBefore(String status, Instant cutoff);

    /**
     * 终态 CAS（ADR-002 P3）：仅当仍 RUNNING 才迁移——cancel（HTTP 线程）与
     * complete/failBestEffort（qa-turn 执行线程）并发时靠原子条件更新避免
     * 乐观锁互踩（实测：cancel 与 runner 迟到失败回写竞争 → 500）。
     * 返回 0 = 已被并发迁移（调用方按库里最新状态收尾）。
     */
    @Modifying(clearAutomatically = true)
    @Query("update versioned QaTurnEntity t set t.status = :status, t.errorCode = :errorCode,"
            + " t.completedAt = :completedAt where t.id = :id and t.status = 'RUNNING'")
    int markTerminalIfRunning(UUID id, String status, String errorCode, Instant completedAt);

    /** P4 输出 guard 命中的失败回写（同 markTerminalIfRunning 的 CAS 语义，额外落 guard_rule）。 */
    @Modifying(clearAutomatically = true)
    @Query("update versioned QaTurnEntity t set t.status = 'FAILED', t.errorCode = :errorCode,"
            + " t.guardRule = :guardRule, t.completedAt = :completedAt"
            + " where t.id = :id and t.status = 'RUNNING'")
    int markGuardBlockedIfRunning(UUID id, String errorCode, String guardRule, Instant completedAt);
}
