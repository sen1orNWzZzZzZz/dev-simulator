package com.example.devsim.runtime.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "evidence")
public class EvidenceEntity {

    @Id
    private UUID id;

    /** ADR-003：冗余自 check_execution。 */
    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "check_execution_id", nullable = false)
    private UUID checkExecutionId;

    @Column(nullable = false)
    private String kind;

    @Column(nullable = false, length = 512)
    private String summary;

    @Column(name = "payload_json", columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    private String payloadJson;

    @Column(nullable = false)
    private String sensitivity = "PUBLIC";

    @Column(nullable = false)
    private boolean redacted = false;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    protected EvidenceEntity() {
    }

    public EvidenceEntity(UUID id, UUID tenantId, UUID checkExecutionId, String kind, String summary,
                          String payloadJson, String sensitivity, boolean redacted) {
        this.id = id;
        this.tenantId = tenantId;
        this.checkExecutionId = checkExecutionId;
        this.kind = kind;
        this.summary = summary;
        this.payloadJson = payloadJson;
        this.sensitivity = sensitivity;
        this.redacted = redacted;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getCheckExecutionId() { return checkExecutionId; }
    public String getKind() { return kind; }
    public String getSummary() { return summary; }
    public String getPayloadJson() { return payloadJson; }
    public String getSensitivity() { return sensitivity; }
    public boolean isRedacted() { return redacted; }
}
