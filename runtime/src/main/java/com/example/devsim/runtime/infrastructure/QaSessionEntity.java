package com.example.devsim.runtime.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

/**
 * 答疑会话（ADR-002 D2）：业务键 (user_id, task_instance_id, agent_policy_version) 唯一，
 * 实例内首次提问时懒创建、复用。harness_session_id 是发往 Agent 侧的唯一标识——
 * 随机 UUID，Agent 永远看不到 user/task 主键（多任务隔离的根基）。
 * 可变聚合（status/lastActivityCursor/lastTurnAt 回写），带 @Version。
 */
@Entity
@Table(name = "qa_session")
public class QaSessionEntity {

    /** 会话状态：ACTIVE / CLOSED / EXPIRED / ERROR。 */
    public static final String STATUS_ACTIVE = "ACTIVE";

    @Id
    private UUID id;

    /** ADR-003：冗余自父实例。 */
    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Column(name = "task_instance_id", nullable = false)
    private UUID taskInstanceId;

    @Column(name = "task_release_id", nullable = false)
    private UUID taskReleaseId;

    /** 创建会话时冻结的发布 digest（实例运行期间 release 不可变，此为冗余证据）。 */
    @Column(name = "task_release_digest", nullable = false)
    private String taskReleaseDigest;

    /** 发往 Agent 侧的会话标识：随机 UUID，不暴露 user/task 主键。 */
    @Column(name = "harness_session_id", nullable = false, unique = true)
    private UUID harnessSessionId;

    /** 业务键之一：策略版本升级即新会话（旧会话封存只读）。 */
    @Column(name = "agent_policy_version", nullable = false)
    private String agentPolicyVersion;

    @Column(nullable = false)
    private String status = STATUS_ACTIVE;

    /** 上次轮次消费到的操作事件游标（下一轮 fromCursor 的起点）。 */
    @Column(name = "last_activity_cursor")
    private Long lastActivityCursor;

    @Column(name = "last_turn_at")
    private Instant lastTurnAt;

    @Version
    @Column(name = "lock_version", nullable = false)
    private long lockVersion;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "closed_at")
    private Instant closedAt;

    protected QaSessionEntity() {
    }

    public QaSessionEntity(UUID id, UUID tenantId, String userId, UUID taskInstanceId,
                           UUID taskReleaseId, String taskReleaseDigest,
                           UUID harnessSessionId, String agentPolicyVersion) {
        this.id = id;
        this.tenantId = tenantId;
        this.userId = userId;
        this.taskInstanceId = taskInstanceId;
        this.taskReleaseId = taskReleaseId;
        this.taskReleaseDigest = taskReleaseDigest;
        this.harnessSessionId = harnessSessionId;
        this.agentPolicyVersion = agentPolicyVersion;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public String getUserId() { return userId; }
    public UUID getTaskInstanceId() { return taskInstanceId; }
    public UUID getTaskReleaseId() { return taskReleaseId; }
    public String getTaskReleaseDigest() { return taskReleaseDigest; }
    public UUID getHarnessSessionId() { return harnessSessionId; }
    public String getAgentPolicyVersion() { return agentPolicyVersion; }
    public String getStatus() { return status; }
    public Long getLastActivityCursor() { return lastActivityCursor; }
    public Instant getLastTurnAt() { return lastTurnAt; }
    public Instant getCreatedAt() { return createdAt; }

    /** 轮次完成后回写消费进度（TX-B 内）。 */
    public void recordTurn(long consumedCursor) {
        this.lastActivityCursor = consumedCursor;
        this.lastTurnAt = Instant.now();
    }
}
