package com.example.devsim.runtime.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/**
 * 操作事件追加行（ADR-002 D5）：答疑/审计共用的操作时间线。
 * append-only：无 @Version、无更新方法；cursor 由 DB identity 生成（insertable=false），
 * 实例内按 cursor 有序，occurredAt 为源侧时间（UNTRUSTED 源不可信，仅展示用）。
 */
@Entity
@Table(name = "task_activity_event")
public class TaskActivityEventEntity {

    @Id
    private UUID id;

    /** 单调游标：DB identity 生成，应用侧只读。 */
    @Column(name = "cursor", insertable = false, updatable = false)
    private Long cursor;

    /** ADR-003：冗余自父实例。 */
    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "task_instance_id", nullable = false)
    private UUID taskInstanceId;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Column(name = "step_key")
    private String stepKey;

    @Column(name = "event_type", nullable = false)
    private String eventType;

    @Column(name = "source", nullable = false)
    private String source;

    @Column(name = "trust", nullable = false)
    private String trust;

    /** 源侧幂等键：uk_activity_event(task_instance_id, event_id)。 */
    @Column(name = "event_id", nullable = false)
    private String eventId;

    /** 已脱敏的限长结构（<=4KiB）。 */
    @Column(name = "payload_json", columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    private String payloadJson;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Column(name = "ingested_at", nullable = false)
    private Instant ingestedAt = Instant.now();

    protected TaskActivityEventEntity() {
    }

    public TaskActivityEventEntity(UUID id, UUID tenantId, UUID taskInstanceId, String userId,
                                   String stepKey, String eventType, String source, String trust,
                                   String eventId, String payloadJson, Instant occurredAt) {
        this.id = id;
        this.tenantId = tenantId;
        this.taskInstanceId = taskInstanceId;
        this.userId = userId;
        this.stepKey = stepKey;
        this.eventType = eventType;
        this.source = source;
        this.trust = trust;
        this.eventId = eventId;
        this.payloadJson = payloadJson;
        this.occurredAt = occurredAt;
    }

    public UUID getId() { return id; }
    public Long getCursor() { return cursor; }
    public UUID getTenantId() { return tenantId; }
    public UUID getTaskInstanceId() { return taskInstanceId; }
    public String getUserId() { return userId; }
    public String getStepKey() { return stepKey; }
    public String getEventType() { return eventType; }
    public String getSource() { return source; }
    public String getTrust() { return trust; }
    public String getEventId() { return eventId; }
    public String getPayloadJson() { return payloadJson; }
    public Instant getOccurredAt() { return occurredAt; }
    public Instant getIngestedAt() { return ingestedAt; }
}
