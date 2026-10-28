package com.example.devsim.course.application;

import com.example.devsim.course.infrastructure.CourseLessonEntity;
import com.example.devsim.course.infrastructure.CourseLessonRepository;
import com.example.devsim.course.infrastructure.CourseReleaseEntity;
import com.example.devsim.course.infrastructure.CourseReleaseRepository;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.application.ReleaseArtifactStore;
import com.example.devsim.task.application.TaskAuthoringService;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.example.devsim.tenant.application.AuditService;
import com.example.devsim.tenant.application.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;

/** Database phase only: compiler/Docker work is completed before this transaction starts. */
@Service
@Profile("!cli")
public class CourseImportTransaction {
    private final CourseReleaseRepository courses;
    private final CourseLessonRepository lessons;
    private final TaskAuthoringService taskAuthoring;
    private final TaskReleaseRepository tasks;
    private final ReleaseArtifactStore artifacts;
    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final ObjectMapper mapper;

    public CourseImportTransaction(CourseReleaseRepository courses, CourseLessonRepository lessons,
                                   TaskAuthoringService taskAuthoring, TaskReleaseRepository tasks,
                                   ReleaseArtifactStore artifacts, JdbcTemplate jdbc,
                                   AuditService audit, ObjectMapper mapper) {
        this.courses = courses;
        this.lessons = lessons;
        this.taskAuthoring = taskAuthoring;
        this.tasks = tasks;
        this.artifacts = artifacts;
        this.jdbc = jdbc;
        this.audit = audit;
        this.mapper = mapper;
    }

    @Transactional(rollbackFor = Exception.class)
    public UUID importCourse(CourseCompiler.CompiledCourse compiled, HttpServletRequest request) throws IOException {
        TenantContext context = TenantContext.require();
        var lock = compiled.lock();
        lock("course/" + context.tenantId() + "/" + lock.courseId());
        var existing = courses.findByTenantIdAndCourseKeyAndVersion(context.tenantId(), lock.courseId(), lock.version());
        if (existing.isPresent()) {
            if (!existing.get().getPackageDigest().equals(compiled.manifest().packageDigest())) {
                throw ApiException.conflict("COURSE_VERSION_CONFLICT", "This course version already has different content", Map.of());
            }
            artifacts.ensureStored(compiled.directory(), compiled.manifest());
            return existing.get().getId();
        }
        // Deterministic ordering prevents deadlocks when two courses share several task IDs.
        lock.lessons().stream().map(lesson -> "course-task/" + context.tenantId() + "/" + lesson.id())
                .sorted().forEach(this::lock);
        var artifact = artifacts.ensureStored(compiled.directory(), compiled.manifest());
        var course = mapper.readTree(java.nio.file.Files.readString(compiled.directory().resolve("course.json")));
        UUID id = UUID.randomUUID();
        courses.saveAndFlush(new CourseReleaseEntity(id, context.tenantId(), lock.courseId(), lock.version(),
                course.path("title").asText(), lock.sourceDigest(), compiled.manifest().packageDigest(),
                artifact.getId(), mapper.writeValueAsString(lock), context.userId()));
        int order = 0;
        for (var lesson : lock.lessons()) {
            var imported = taskAuthoring.importExtractedPackage(compiled.directory().resolve(lesson.taskDir()), context.username());
            var task = tasks.findById(imported.releaseId()).orElseThrow();
            if (!context.tenantId().equals(task.getTenantId()) || !lesson.packageDigest().equals(task.getPackageDigest())) {
                throw new IllegalStateException("Imported task does not match the course lock");
            }
            lessons.save(new CourseLessonEntity(context.tenantId(), id, lesson.id(), order++, task.getId(),
                    lesson.taskDir(), lesson.packageDigest(), mapper.writeValueAsString(lesson.dependsOn())));
        }
        lessons.flush();
        audit.record("COURSE_IMPORT", "course_release", id.toString(), null,
                "course=" + lock.courseId() + " version=" + lock.version() + " STATIC_ONLY", null, request);
        return id;
    }

    private void lock(String scope) {
        jdbc.execute((java.sql.Connection connection) -> {
            try (var statement = connection.prepareStatement("select pg_advisory_xact_lock(hashtextextended(?, 0))")) {
                statement.setString(1, scope);
                statement.execute();
            }
            return null;
        });
    }
}
