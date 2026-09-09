package com.example.devsim.learning.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** 开课成员（设计文档 §7 OfferingMember + §8.3 资源级角色）：首期直接以 role 列表达。 */
@Entity
@Table(name = "offering_member")
public class OfferingMemberEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "offering_id", nullable = false)
    private UUID offeringId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    /** COURSE_OWNER / INSTRUCTOR / TEACHING_ASSISTANT / LEARNER / GRADER */
    @Column(nullable = false)
    private String role;

    /** ACTIVE / LEFT */
    @Column(nullable = false)
    private String status = "ACTIVE";

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    protected OfferingMemberEntity() {
    }

    public OfferingMemberEntity(UUID id, UUID tenantId, UUID offeringId, UUID userId, String role) {
        this.id = id;
        this.tenantId = tenantId;
        this.offeringId = offeringId;
        this.userId = userId;
        this.role = role;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getOfferingId() { return offeringId; }
    public UUID getUserId() { return userId; }
    public String getRole() { return role; }
    public String getStatus() { return status; }

    public void leave() {
        this.status = "LEFT";
    }
}
