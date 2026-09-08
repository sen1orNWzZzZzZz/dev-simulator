package com.example.devsim.runtime.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/** One check execution — child record of a CheckRun (ADR-001 D4). Terminal states are written exactly once. */
@Entity
@Table(name = "check_execution")
public class CheckExecutionEntity {

    @Id
    private UUID id;

    /** ADR-003：冗余自父实例。 */
    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    /** 所属 CheckRun；P1 前历史行为空（V4 回填后非空）。 */
    @Column(name = "check_run_id")
    private UUID checkRunId;

    @Column(name = "task_instance_id", nullable = false)
    private UUID taskInstanceId;

    @Column(name = "step_instance_id")
    private UUID stepInstanceId;

    @Column(name = "check_key", nullable = false)
    private String checkKey;

    /** MANUAL / INTERVAL / EVENT / SYSTEM */
    @Column(name = "trigger_type", nullable = false)
    private String triggerType;

    /** QUEUED / RUNNING / PASSED / FAILED / ERROR / TIMEOUT / CANCELLED */
    @Column(nullable = false)
    private String status;

    /** Client idempotency key for manual triggers. */
    @Column(name = "command_id")
    private String commandId;

    @Column(name = "expected_json", columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    private String expectedJson;

    @Column(name = "actual_json", columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    private String actualJson;

    @Column(name = "diagnostics_json", columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    private String diagnosticsJson;

    @Column(length = 1024)
    private String summary;

    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt = Instant.now();

    @Column(name = "ended_at")
    private Instant endedAt;

    protected CheckExecutionEntity() {
    }

    public CheckExecutionEntity(UUID id, UUID tenantId, UUID checkRunId, UUID taskInstanceId,
                                UUID stepInstanceId, String checkKey, String triggerType,
                                String status, String commandId) {
        this.id = id;
        this.tenantId = tenantId;
        this.checkRunId = checkRunId;
        this.taskInstanceId = taskInstanceId;
        this.stepInstanceId = stepInstanceId;
        this.checkKey = checkKey;
        this.triggerType = triggerType;
        this.status = status;
        this.commandId = commandId;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getCheckRunId() { return checkRunId; }
    public UUID getTaskInstanceId() { return taskInstanceId; }
    public UUID getStepInstanceId() { return stepInstanceId; }
    public String getCheckKey() { return checkKey; }
    public String getTriggerType() { return triggerType; }
    public String getStatus() { return status; }
    public String getCommandId() { return commandId; }
    public String getExpectedJson() { return expectedJson; }
    public String getActualJson() { return actualJson; }
    public String getDiagnosticsJson() { return diagnosticsJson; }
    public String getSummary() { return summary; }
    public Long getDurationMs() { return durationMs; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getEndedAt() { return endedAt; }

    /** Terminal write — must only happen once per execution (callers enforce via status guard). */
    public void finish(String terminalStatus, String summary, String expectedJson, String actualJson,
                       String diagnosticsJson, long durationMs) {
        this.status = terminalStatus;
        this.summary = summary;
        this.expectedJson = expectedJson;
        this.actualJson = actualJson;
        this.diagnosticsJson = diagnosticsJson;
        this.durationMs = durationMs;
        this.endedAt = Instant.now();
    }
}
