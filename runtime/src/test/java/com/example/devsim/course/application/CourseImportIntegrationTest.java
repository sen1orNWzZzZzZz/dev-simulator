package com.example.devsim.course.application;

import com.example.devsim.course.domain.CourseImageResolver;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.application.ReleaseArtifactStore;
import com.example.devsim.task.application.TaskAuthoringService;
import com.example.devsim.task.application.TaskPackageManifestBuilder;
import com.example.devsim.task.application.TaskPackageValidator;
import com.example.devsim.task.application.TaskYamlLoader;
import com.example.devsim.tenant.application.AuditService;
import com.example.devsim.tenant.application.PermissionService;
import com.example.devsim.tenant.application.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real Flyway + PostgreSQL + JPA transactions; only Docker image inspection is replaced by a fixed ID. */
@SpringBootTest(classes = CourseImportIntegrationTest.Config.class, properties = "spring.main.web-application-type=none")
@Testcontainers(disabledWithoutDocker = true)
class CourseImportIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    @TempDir static Path storage;
    @TempDir Path directory;
    @Autowired CourseImportService courses;
    @Autowired TaskAuthoringService tasks;
    @Autowired JdbcTemplate jdbc;
    private UUID tenant;
    private UUID user;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("devsim.artifact-store.dir", () -> storage.resolve("artifacts").toString());
        registry.add("devsim.course-build-root", () -> storage.resolve("builds").toString());
    }

    @Configuration
    @EnableAutoConfiguration
    @EntityScan("com.example.devsim")
    @EnableJpaRepositories("com.example.devsim")
    @Import({CourseCompiler.class, CoursePackageValidator.class, CourseImportService.class,
            CourseImportTransaction.class, TaskAuthoringService.class, TaskPackageManifestBuilder.class,
            ReleaseArtifactStore.class, TaskYamlLoader.class, PermissionService.class, AuditService.class})
    static class Config {
        @Bean ObjectMapper objectMapper() { return CourseFixture.JSON; }
        @Bean TaskPackageValidator taskPackageValidator() { return CourseFixture.validator(); }
        @Bean CourseImageResolver imageResolver() {
            return ref -> new CourseImageResolver.ImageLock(ref, CourseFixture.IMAGE, "linux/amd64");
        }
    }

    @BeforeEach
    void setUp() {
        tenant = newTenant();
        user = UUID.randomUUID();
        jdbc.update("insert into app_user(id,username,password_hash,role) values (?,?,'x','TASK_AUTHOR')", user, "author-" + user);
        context(tenant, Set.of("TASK_AUTHOR"), Set.of("TASK_AUTHORING"));
    }

    @AfterEach void clearContext() { TenantContext.clear(); }

    private UUID newTenant() {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into tenant(id,code,name,type) values (?,?,'Course tests','EDUCATION')", id, "course-" + id);
        return id;
    }

    private void context(UUID id, Set<String> permissions, Set<String> capabilities) {
        TenantContext.set(new TenantContext(user, "author-" + user, "TASK_AUTHOR", id, "test", "EDUCATION",
                null, List.of("TASK_AUTHOR"), permissions, capabilities));
    }

    @Test
    void importsAllLessonsAsDraftAndRepeatIsIdempotent() throws Exception {
        Path source = CourseFixture.source(directory.resolve("source"), "first-course", "first", "second");
        var course = courses.importDirectory(source, null);
        var repeat = courses.importDirectory(source, null);
        assertThat(repeat.releaseId()).isEqualTo(course.releaseId());
        assertThat(course.status()).isEqualTo("DRAFT");
        assertThat(course.validationLevel()).isEqualTo("STATIC_ONLY");
        assertThat(course.lessons()).hasSize(2).allMatch(lesson -> "DRAFT".equals(lesson.status()));
        assertThat(course.lessons().get(1).dependsOn()).containsExactly("first");
        assertThat(count("course_release")).isEqualTo(1);
        assertThat(count("task_release")).isEqualTo(2);
        String definition = jdbc.queryForObject("select definition_json::text from task_release where id=?", String.class,
                course.lessons().get(0).taskReleaseId());
        assertThat(definition).contains(CourseFixture.IMAGE);
    }

    @Test
    void sameVersionWithChangedGuideFailsAndSnapshotStaysFrozen() throws Exception {
        Path source = CourseFixture.source(directory.resolve("source"), "version-course", "first");
        var original = courses.importDirectory(source, null);
        String uri = jdbc.queryForObject("select a.storage_uri from task_artifact a join course_release c on c.artifact_id=a.id where c.id=?",
                String.class, original.releaseId());
        Files.writeString(source.resolve("teacher-guide.md"), "changed");
        assertCode(() -> courses.importDirectory(source, null), "COURSE_VERSION_CONFLICT");
        assertThat(Files.readString(Path.of(uri).resolve("teacher-guide.md"))).isEqualTo("Course guide\n");
        assertThat(count("course_release")).isEqualTo(1);
        assertThat(count("task_release")).isEqualTo(1);
    }

    @Test
    void laterTaskConflictRollsBackParentEarlierTaskDefinitionsAndArtifactRows() throws Exception {
        Path source = CourseFixture.source(directory.resolve("source"), "rollback-course", "good", "conflict");
        tasks.importExtractedPackage(source.resolve("tasks/conflict"), "author");
        long artifactsBefore = jdbc.queryForObject("select count(*) from task_artifact", Long.class);
        assertCode(() -> courses.importDirectory(source, null), "TASK_DEF_VERSION_EXISTS");
        assertThat(count("course_release")).isZero();
        assertThat(count("course_release_lesson")).isZero();
        assertThat(count("task_release")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from task_definition where tenant_id=? and task_key='good'", Long.class, tenant)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from task_artifact", Long.class)).isEqualTo(artifactsBefore);
        // Retry uses already-installed physical blobs even though their database registration rolled back.
        Path task = source.resolve("tasks/conflict/task.yaml");
        Files.writeString(task, Files.readString(task).replace("version: 1.0.0", "version: 1.0.1"));
        assertThat(courses.importDirectory(source, null).lessons()).hasSize(2);
        assertThat(count("task_release")).isEqualTo(3);
    }

    @Test
    void tenantsOwnIndependentReleasesSharePhysicalArtifactAndCannotReadEachOther() throws Exception {
        Path source = CourseFixture.source(directory.resolve("source"), "shared-course", "first");
        var first = courses.importDirectory(source, null);
        UUID secondTenant = newTenant();
        context(secondTenant, Set.of("TASK_AUTHOR"), Set.of("TASK_AUTHORING"));
        var second = courses.importDirectory(source, null);
        assertThat(second.releaseId()).isNotEqualTo(first.releaseId());
        assertThat(second.lessons().get(0).taskReleaseId()).isNotEqualTo(first.lessons().get(0).taskReleaseId());
        assertThat(second.packageDigest()).isEqualTo(first.packageDigest());
        assertCode(() -> courses.get(first.releaseId()), "COURSE_NOT_FOUND");
        var shared = jdbc.queryForList("select artifact_id from course_release where id in (?,?)", UUID.class, first.releaseId(), second.releaseId());
        assertThat(shared).hasSize(2).containsOnly(shared.get(0));
        // PostgreSQL composite FK independently prevents mixing a lesson with another tenant's release.
        assertThatThrownBy(() -> jdbc.update("update course_release_lesson set task_release_id=? where course_release_id=?",
                first.lessons().get(0).taskReleaseId(), second.releaseId())).hasMessageContaining("fk_course_lesson_task");
    }

    @Test
    void concurrentImportsReturnOneCompleteRelease() throws Exception {
        Path source = CourseFixture.source(directory.resolve("source"), "concurrent-course", "first", "second");
        try (var pool = Executors.newFixedThreadPool(2)) {
            var action = (java.util.concurrent.Callable<UUID>) () -> {
                context(tenant, Set.of("TASK_AUTHOR"), Set.of("TASK_AUTHORING"));
                try { return courses.importDirectory(source, null).releaseId(); }
                finally { TenantContext.clear(); }
            };
            var a = pool.submit(action);
            var b = pool.submit(action);
            assertThat(a.get(45, TimeUnit.SECONDS)).isEqualTo(b.get(45, TimeUnit.SECONDS));
        }
        assertThat(count("course_release")).isEqualTo(1);
        assertThat(count("task_release")).isEqualTo(2);
    }

    @Test
    void permissionsAndCapabilitiesAreRequiredBeforeFilesystemAccess() {
        context(tenant, Set.of(), Set.of("TASK_AUTHORING"));
        assertCode(() -> courses.importDirectory(directory.resolve("missing"), null), "PERMISSION_DENIED");
        context(tenant, Set.of("TASK_AUTHOR"), Set.of());
        assertCode(() -> courses.importDirectory(directory.resolve("missing"), null), "CAPABILITY_NOT_GRANTED");
        context(tenant, Set.of("TASK_REVIEW"), Set.of("TASK_REVIEW"));
        assertThat(courses.list()).isEmpty();
        assertCode(() -> courses.importDirectory(directory, null), "PERMISSION_DENIED");
    }

    private long count(String table) {
        return jdbc.queryForObject("select count(*) from " + table + " where tenant_id=?", Long.class, tenant);
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable action, String code) {
        assertThatThrownBy(action).isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).code()).isEqualTo(code));
    }
}
