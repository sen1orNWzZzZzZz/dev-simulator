package com.example.devsim.runtime.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/**
 * ADR-001 D4 CheckRun 聚合：一次检测触发（一个 commandId）一行，
 * check_execution 是其子记录。QUEUED/RUNNING 由部分唯一索引保证
 * 同一步骤（或同一实例的 finalChecks）同时只有一个活动 run。
 */
@Entity
@Table(name = "check_run")
public class CheckRunEntity {

    @Id
    private UUID id;

    /** ADR-003：冗余自父实例。 */
    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "task_instance_id", nullable = false)
    private UUID taskInstanceId;

    /** null = finalChecks（SYSTEM 触发，不绑定步骤）。 */
    @Column(name = "step_instance_id")
    private UUID stepInstanceId;

    /** 客户端幂等键；legacy 回填行为 'legacy:<execution-id>'。 */
    @Column(name = "command_id")
    private String commandId;

    /** MANUAL / INTERVAL / EVENT / SYSTEM */
    @Column(name = "trigger_type", nullable = false)
    private String triggerType;

    /** QUEUED / RUNNING / PASSED / FAILED / ERROR / TIMEOUT / CANCELLED */
    @Column(nullable = false)
    private String status;

    /** 编译后的验证计划快照（P1：本步骤 check 列表）。 */
    @Column(name = "plan_json", columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    private String planJson;

    @Version
    @Column(name = "lock_version", nullable = false)
    private long lockVersion;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "ended_at")
    private Instant endedAt;

    protected CheckRunEntity() {
    }

    public CheckRunEntity(UUID id, UUID tenantId, UUID taskInstanceId, UUID stepInstanceId,
                          String triggerType, String status, String commandId) {
        this.id = id;
        this.tenantId = tenantId;
        this.taskInstanceId = taskInstanceId;
        this.stepInstanceId = stepInstanceId;
        this.triggerType = triggerType;
        this.status = status;
        this.commandId = commandId;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getTaskInstanceId() { return taskInstanceId; }
    public UUID getStepInstanceId() { return stepInstanceId; }
    public String getCommandId() { return commandId; }
    public String getTriggerType() { return triggerType; }
    public String getStatus() { return status; }
    public String getPlanJson() { return planJson; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getEndedAt() { return endedAt; }

    public void setPlanJson(String planJson) {
        this.planJson = planJson;
    }

    public void markRunning() {
        this.status = "RUNNING";
        this.startedAt = Instant.now();
    }

    /** Terminal write — must only happen once per run (callers enforce via state machine). */
    public void finish(String terminalStatus) {
        this.status = terminalStatus;
        this.endedAt = Instant.now();
    }
}
