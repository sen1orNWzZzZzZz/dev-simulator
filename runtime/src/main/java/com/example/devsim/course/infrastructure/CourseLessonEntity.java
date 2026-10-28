package com.example.devsim.course.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.UUID;

@Entity
@Table(name = "course_release_lesson")
public class CourseLessonEntity {
    @Id private UUID id;
    @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "course_release_id", nullable = false) private UUID courseReleaseId;
    @Column(name = "lesson_key", nullable = false) private String lessonKey;
    @Column(name = "lesson_order", nullable = false) private int lessonOrder;
    @Column(name = "task_release_id", nullable = false) private UUID taskReleaseId;
    @Column(name = "task_dir", nullable = false) private String taskDir;
    @Column(name = "package_digest", nullable = false) private String packageDigest;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "depends_on_json", nullable = false, columnDefinition = "jsonb") private String dependsOnJson;

    protected CourseLessonEntity() {
    }

    public CourseLessonEntity(UUID tenantId, UUID courseReleaseId, String lessonKey, int lessonOrder,
                              UUID taskReleaseId, String taskDir, String packageDigest, String dependsOnJson) {
        this.id = UUID.randomUUID();
        this.tenantId = tenantId;
        this.courseReleaseId = courseReleaseId;
        this.lessonKey = lessonKey;
        this.lessonOrder = lessonOrder;
        this.taskReleaseId = taskReleaseId;
        this.taskDir = taskDir;
        this.packageDigest = packageDigest;
        this.dependsOnJson = dependsOnJson;
    }

    public String getLessonKey() { return lessonKey; }
    public int getLessonOrder() { return lessonOrder; }
    public UUID getTaskReleaseId() { return taskReleaseId; }
    public String getTaskDir() { return taskDir; }
    public String getPackageDigest() { return packageDigest; }
    public String getDependsOnJson() { return dependsOnJson; }
}
