package com.example.devsim.learning.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** 开课/批次（设计文档 §7 Offering）：学校=学期开课，企业=培训批次。 */
@Entity
@Table(name = "offering")
public class OfferingEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "program_id", nullable = false)
    private UUID programId;

    @Column(nullable = false)
    private String code;

    @Column(nullable = false)
    private String name;

    /** OPEN / CLOSED */
    @Column(nullable = false)
    private String status = "OPEN";

    @Column(name = "starts_on")
    private LocalDate startsOn;

    @Column(name = "ends_on")
    private LocalDate endsOn;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    @jakarta.persistence.Version
    @Column(name = "version", nullable = false)
    private long version;

    protected OfferingEntity() {
    }

    public OfferingEntity(UUID id, UUID tenantId, UUID programId, String code, String name,
                          LocalDate startsOn, LocalDate endsOn) {
        this.id = id;
        this.tenantId = tenantId;
        this.programId = programId;
        this.code = code;
        this.name = name;
        this.startsOn = startsOn;
        this.endsOn = endsOn;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getProgramId() { return programId; }
    public String getCode() { return code; }
    public String getName() { return name; }
    public String getStatus() { return status; }
    public LocalDate getStartsOn() { return startsOn; }
    public LocalDate getEndsOn() { return endsOn; }

    public void close() {
        this.status = "CLOSED";
        this.updatedAt = Instant.now();
    }
}
