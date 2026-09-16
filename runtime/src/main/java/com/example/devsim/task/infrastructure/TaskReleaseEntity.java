package com.example.devsim.task.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/** Immutable published snapshot of a task definition. definition_json never updates. */
@Entity
@Table(name = "task_release")
public class TaskReleaseEntity {

    @Id
    private UUID id;

    /** ADR-003：与所属 definition 同租户。 */
    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "task_definition_id", nullable = false)
    private UUID taskDefinitionId;

    @Column(nullable = false)
    private String version;

    @Column(name = "api_version", nullable = false)
    private String apiVersion;

    /** task.yaml 的 SHA-256（定义 digest，兼容保留；BE-003 起去重语义由 packageDigest 承担）。 */
    @Column(nullable = false)
    private String digest;

    /** BE-003：规范化全包 SHA-256（覆盖 starter/fixtures/tests 等全部有效文件）；历史行为 null。 */
    @Column(name = "package_digest")
    private String packageDigest;

    /** BE-003：不可变制品快照（发布后实例启动/评审复检只读该快照）。 */
    @Column(name = "artifact_id")
    private UUID artifactId;

    @Column(name = "definition_json", nullable = false, columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    private String definitionJson;

    @Column(nullable = false)
    private String status = "DRAFT";

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    protected TaskReleaseEntity() {
    }

    public TaskReleaseEntity(UUID id, UUID tenantId, UUID taskDefinitionId, String version,
                             String apiVersion, String digest, String definitionJson) {
        this.id = id;
        this.tenantId = tenantId;
        this.taskDefinitionId = taskDefinitionId;
        this.version = version;
        this.apiVersion = apiVersion;
        this.digest = digest;
        this.definitionJson = definitionJson;
    }

    /** BE-003：绑定全包 digest 与制品快照（导入路径必须设置，历史行为 null）。 */
    public void bindArtifact(String packageDigest, UUID artifactId) {
        this.packageDigest = packageDigest;
        this.artifactId = artifactId;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getTaskDefinitionId() { return taskDefinitionId; }
    public String getVersion() { return version; }
    public String getApiVersion() { return apiVersion; }
    public String getDigest() { return digest; }
    public String getPackageDigest() { return packageDigest; }
    public UUID getArtifactId() { return artifactId; }
    public String getDefinitionJson() { return definitionJson; }
    public String getStatus() { return status; }
    public Instant getPublishedAt() { return publishedAt; }

    /** Status legality is judged by TaskReleaseStateMachine; callers record a task_review row. */
    public void setStatus(String status) {
        this.status = status;
    }

    public void markPublished() {
        this.status = "PUBLISHED";
        this.publishedAt = Instant.now();
    }
}
