package com.example.devsim.runtime.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * 工具调用审计行（ADR-002 D8/D4）：sidecar 每次调用 Context Gateway 只读工具
 * 落一行（ALLOW/DENY 都记）。append-only：无 @Version、无更新方法。
 * 与 tool-summary 事件同事务产生（audit↔event 原子一致）。
 */
@Entity
@Table(name = "qa_tool_audit")
public class QaToolAuditEntity {

    @Id
    private UUID id;

    /** ADR-003：冗余自 qa_turn。 */
    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "qa_turn_id", nullable = false)
    private UUID qaTurnId;

    /** get_task_context / get_recent_operations / get_check_evidence */
    @Column(nullable = false)
    private String tool;

    /** 请求参数的 sha256（参数可能含查询内容，不落明文）。 */
    @Column(name = "request_hash")
    private String requestHash;

    /** 触达范围（服务端解析后标注，如 instance:xxx step:yyy）。 */
    @Column(name = "resource_scope")
    private String resourceScope;

    @Column(name = "result_size")
    private Integer resultSize;

    /** ALLOW / DENY */
    @Column(nullable = false)
    private String decision;

    @Column(name = "latency_ms")
    private Long latencyMs;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    protected QaToolAuditEntity() {
    }

    public QaToolAuditEntity(UUID id, UUID tenantId, UUID qaTurnId, String tool, String requestHash,
                             String resourceScope, Integer resultSize, String decision, Long latencyMs) {
        this.id = id;
        this.tenantId = tenantId;
        this.qaTurnId = qaTurnId;
        this.tool = tool;
        this.requestHash = requestHash;
        this.resourceScope = resourceScope;
        this.resultSize = resultSize;
        this.decision = decision;
        this.latencyMs = latencyMs;
    }

    public UUID getId() { return id; }
    public UUID getQaTurnId() { return qaTurnId; }
    public String getTool() { return tool; }
    public String getRequestHash() { return requestHash; }
    public String getResourceScope() { return resourceScope; }
    public Integer getResultSize() { return resultSize; }
    public String getDecision() { return decision; }
    public Long getLatencyMs() { return latencyMs; }
    public Instant getCreatedAt() { return createdAt; }
}
