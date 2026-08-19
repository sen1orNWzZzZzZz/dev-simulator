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

    @Column(name = "task_definition_id", nullable = false)
    private UUID taskDefinitionId;

    @Column(nullable = false)
    private String version;

    @Column(name = "api_version", nullable = false)
    private String apiVersion;

    /** SHA-256 of the normalized task.yaml; unique across all releases. */
    @Column(nullable = false, unique = true)
    private String digest;

    @Column(name = "definition_json", nullable = false, columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    private String definitionJson;

    @Column(nullable = false)
    private String status = "PUBLISHED";

    @Column(name = "published_at", nullable = false)
    private Instant publishedAt = Instant.now();

    protected TaskReleaseEntity() {
    }

    public TaskReleaseEntity(UUID id, UUID taskDefinitionId, String version, String apiVersion,
                             String digest, String definitionJson) {
        this.id = id;
        this.taskDefinitionId = taskDefinitionId;
        this.version = version;
        this.apiVersion = apiVersion;
        this.digest = digest;
        this.definitionJson = definitionJson;
    }

    public UUID getId() { return id; }
    public UUID getTaskDefinitionId() { return taskDefinitionId; }
    public String getVersion() { return version; }
    public String getApiVersion() { return apiVersion; }
    public String getDigest() { return digest; }
    public String getDefinitionJson() { return definitionJson; }
    public String getStatus() { return status; }
    public Instant getPublishedAt() { return publishedAt; }
}
