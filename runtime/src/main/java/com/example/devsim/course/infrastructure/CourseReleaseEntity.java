package com.example.devsim.course.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "course_release")
public class CourseReleaseEntity {
    @Id private UUID id;
    @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "course_key", nullable = false) private String courseKey;
    @Column(nullable = false) private String version;
    @Column(nullable = false) private String title;
    @Column(name = "source_digest", nullable = false) private String sourceDigest;
    @Column(name = "package_digest", nullable = false) private String packageDigest;
    @Column(name = "artifact_id", nullable = false) private UUID artifactId;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "lock_json", nullable = false, columnDefinition = "jsonb") private String lockJson;
    @Column(nullable = false) private String status = "DRAFT";
    @Column(name = "validation_level", nullable = false) private String validationLevel = "STATIC_ONLY";
    @Column(name = "created_by", nullable = false) private UUID createdBy;
    @Column(name = "created_at", nullable = false) private Instant createdAt = Instant.now();
    @Column(name = "published_at") private Instant publishedAt;

    protected CourseReleaseEntity() {
    }

    public CourseReleaseEntity(UUID id, UUID tenantId, String courseKey, String version, String title,
                               String sourceDigest, String packageDigest, UUID artifactId,
                               String lockJson, UUID createdBy) {
        this.id = id;
        this.tenantId = tenantId;
        this.courseKey = courseKey;
        this.version = version;
        this.title = title;
        this.sourceDigest = sourceDigest;
        this.packageDigest = packageDigest;
        this.artifactId = artifactId;
        this.lockJson = lockJson;
        this.createdBy = createdBy;
    }

    public UUID getId() { return id; }
    public void publishVerified() { this.status="PUBLISHED";this.validationLevel="AUTHOR_VERIFIED";this.publishedAt=Instant.now(); }
    public UUID getTenantId() { return tenantId; }
    public String getCourseKey() { return courseKey; }
    public String getVersion() { return version; }
    public String getTitle() { return title; }
    public String getSourceDigest() { return sourceDigest; }
    public String getPackageDigest() { return packageDigest; }
    public UUID getArtifactId() { return artifactId; }
    public String getLockJson() { return lockJson; }
    public String getStatus() { return status; }
    public String getValidationLevel() { return validationLevel; }
    public Instant getCreatedAt() { return createdAt; }
}
