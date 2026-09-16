package com.example.devsim.task.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/**
 * BE-003：不可变任务制品（内容寻址存储）。同一 package_digest 全局只存一份物理 blob；
 * 与 task_release 解耦——release 按租户独立，blob 可跨租户共享（只读快照语义）。
 */
@Entity
@Table(name = "task_artifact")
public class TaskArtifactEntity {

    @Id
    private UUID id;

    /** 规范化全包 SHA-256（TaskPackageManifestBuilder）。 */
    @Column(name = "package_digest", nullable = false, unique = true)
    private String packageDigest;

    /** 只读快照目录（artifact store 内的绝对路径）。 */
    @Column(name = "storage_uri", nullable = false)
    private String storageUri;

    @Column(name = "manifest_json", nullable = false, columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    private String manifestJson;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    protected TaskArtifactEntity() {
    }

    public TaskArtifactEntity(UUID id, String packageDigest, String storageUri,
                              String manifestJson, long sizeBytes) {
        this.id = id;
        this.packageDigest = packageDigest;
        this.storageUri = storageUri;
        this.manifestJson = manifestJson;
        this.sizeBytes = sizeBytes;
    }

    public UUID getId() { return id; }
    public String getPackageDigest() { return packageDigest; }
    public String getStorageUri() { return storageUri; }
    public String getManifestJson() { return manifestJson; }
    public long getSizeBytes() { return sizeBytes; }
}
