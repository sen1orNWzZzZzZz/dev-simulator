package com.example.devsim.task.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "task_definition")
public class TaskDefinitionEntity {

    @Id
    private UUID id;

    @Column(name = "task_key", nullable = false, unique = true)
    private String taskKey;

    @Column(nullable = false)
    private String title;

    /** DRAFT / VALIDATING / TESTED / PUBLISHED / DEPRECATED / ARCHIVED */
    @Column(nullable = false)
    private String status;

    @Column(name = "latest_version")
    private String latestVersion;

    /** Absolute host path of the imported task package (workspace starter, fixtures). */
    @Column(name = "package_dir", length = 1024)
    private String packageDir;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected TaskDefinitionEntity() {
    }

    public TaskDefinitionEntity(UUID id, String taskKey, String title, String status) {
        this.id = id;
        this.taskKey = taskKey;
        this.title = title;
        this.status = status;
    }

    public UUID getId() { return id; }
    public String getTaskKey() { return taskKey; }
    public String getTitle() { return title; }
    public String getStatus() { return status; }
    public String getLatestVersion() { return latestVersion; }
    public String getPackageDir() { return packageDir; }
    public Instant getUpdatedAt() { return updatedAt; }

    public void setPackageDir(String packageDir) {
        this.packageDir = packageDir;
        this.updatedAt = Instant.now();
    }

    /** Workflow status transitions are driven by TaskReviewService (docs §9.1). */
    public void setStatus(String status) {
        this.status = status;
        this.updatedAt = Instant.now();
    }

    public void markPublished(String version) {
        this.status = "PUBLISHED";
        this.latestVersion = version;
        this.updatedAt = Instant.now();
    }
}
