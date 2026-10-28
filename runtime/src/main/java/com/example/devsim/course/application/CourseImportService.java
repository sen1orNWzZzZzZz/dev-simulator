package com.example.devsim.course.application;

import com.example.devsim.course.infrastructure.CourseLessonRepository;
import com.example.devsim.course.infrastructure.CourseReleaseEntity;
import com.example.devsim.course.infrastructure.CourseReleaseRepository;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.application.PackageSnapshotFiles;
import com.example.devsim.task.application.SecureZipExtractor;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.example.devsim.tenant.application.PermissionService;
import com.example.devsim.tenant.application.TenantContext;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;

@Service
@Profile("!cli")
public class CourseImportService {
    private final CourseCompiler compiler;
    private final CourseImportTransaction transaction;
    private final CourseReleaseRepository courses;
    private final CourseLessonRepository lessons;
    private final TaskReleaseRepository tasks;
    private final PermissionService permissions;
    private final ObjectMapper mapper;
    private final List<Path> roots;
    private final Path workRoot;
    private final Semaphore builds;

    public CourseImportService(CourseCompiler compiler, CourseImportTransaction transaction,
                               CourseReleaseRepository courses, CourseLessonRepository lessons,
                               TaskReleaseRepository tasks, PermissionService permissions, ObjectMapper mapper,
                               @Value("${devsim.course-package-roots:}") String roots,
                               @Value("${devsim.course-build-root:${java.io.tmpdir}}") String workRoot,
                               @Value("${devsim.course-build-concurrency:2}") int concurrency) {
        this.compiler = compiler;
        this.transaction = transaction;
        this.courses = courses;
        this.lessons = lessons;
        this.tasks = tasks;
        this.permissions = permissions;
        this.mapper = mapper;
        this.roots = Arrays.stream(roots.split(",")).map(String::trim).filter(value -> !value.isEmpty())
                .map(value -> Path.of(value).toAbsolutePath().normalize()).toList();
        this.workRoot = Path.of(workRoot).toAbsolutePath().normalize();
        if (concurrency < 1) throw new IllegalArgumentException("course-build-concurrency must be positive");
        this.builds = new Semaphore(concurrency);
    }

    public CourseView importDirectory(Path directory, HttpServletRequest request) throws IOException {
        requireAuthor();
        final Path real;
        try {
            real = directory.toRealPath();
        } catch (IOException e) {
            throw ApiException.badRequest("COURSE_DIR_INVALID", "Course directory is missing or unreadable");
        }
        boolean allowed = roots.isEmpty();
        for (Path root : roots) {
            if (real.startsWith(root.toRealPath())) allowed = true;
        }
        if (!allowed) throw ApiException.badRequest("COURSE_DIR_FORBIDDEN", "Directory is outside configured course package roots");
        return buildAndImport(real, request);
    }

    public CourseView importZip(Path zip, HttpServletRequest request) throws IOException {
        requireAuthor();
        acquire();
        Path extracted = null;
        try {
            extracted = PackageSnapshotFiles.temporary(workRoot);
            new SecureZipExtractor().extract(zip, extracted);
            return prepareAndImport(extracted, request);
        } finally {
            try {
                if (extracted != null) PackageSnapshotFiles.deleteTemporary(extracted);
            } finally {
                builds.release();
            }
        }
    }

    private CourseView buildAndImport(Path directory, HttpServletRequest request) throws IOException {
        acquire();
        try {
            return prepareAndImport(directory, request);
        } finally {
            builds.release();
        }
    }

    private CourseView prepareAndImport(Path directory, HttpServletRequest request) throws IOException {
        try (var compiled = compiler.prepare(directory, workRoot)) {
            UUID id = transaction.importCourse(compiled, request);
            return get(id);
        }
    }

    public List<CourseView> list() {
        requireRead();
        return courses.findByTenantIdOrderByCreatedAtDesc(TenantContext.requireTenantId()).stream().map(this::view).toList();
    }

    public CourseView get(UUID id) {
        requireRead();
        return view(courses.findByTenantIdAndId(TenantContext.requireTenantId(), id)
                .orElseThrow(() -> ApiException.notFound("COURSE_NOT_FOUND", "Course release not found")));
    }

    private CourseView view(CourseReleaseEntity course) {
        var children = lessons.findByTenantIdAndCourseReleaseIdOrderByLessonOrder(course.getTenantId(), course.getId()).stream()
                .map(lesson -> {
                    var task = tasks.findById(lesson.getTaskReleaseId()).orElseThrow();
                    try {
                        return new LessonView(lesson.getLessonKey(), lesson.getLessonOrder(), lesson.getTaskReleaseId(),
                                task.getVersion(), task.getStatus(), lesson.getTaskDir(), lesson.getPackageDigest(),
                                mapper.readValue(lesson.getDependsOnJson(), new TypeReference<List<String>>() {}));
                    } catch (IOException e) {
                        throw new IllegalStateException("Invalid persisted prerequisite data", e);
                    }
                }).toList();
        return new CourseView(course.getId(), course.getCourseKey(), course.getVersion(), course.getTitle(),
                course.getStatus(), course.getValidationLevel(), course.getSourceDigest(), course.getPackageDigest(),
                course.getCreatedAt(), children);
    }

    private void requireAuthor() {
        permissions.require(PermissionService.TASK_AUTHOR);
        permissions.requireAnyCapability("TASK_AUTHORING", "PERSONAL_LAB");
    }

    private void requireRead() {
        if (!permissions.has(PermissionService.TASK_AUTHOR) && !permissions.has(PermissionService.TASK_REVIEW)) {
            throw new ApiException("COURSE_ACCESS_DENIED", HttpStatus.FORBIDDEN, "Course authoring permission is required", null);
        }
        permissions.requireAnyCapability("TASK_AUTHORING", "TASK_REVIEW", "PERSONAL_LAB");
    }

    private void acquire() {
        if (!builds.tryAcquire()) {
            throw new ApiException("COURSE_BUILD_BUSY", HttpStatus.SERVICE_UNAVAILABLE, "Course build capacity is busy; retry later", null);
        }
    }

    public record CourseView(UUID releaseId, String courseKey, String version, String title, String status,
                             String validationLevel, String sourceDigest, String packageDigest,
                             Instant createdAt, List<LessonView> lessons) {
    }

    public record LessonView(String id, int order, UUID taskReleaseId, String version, String status,
                             String taskDir, String packageDigest, List<String> dependsOn) {
    }
}
