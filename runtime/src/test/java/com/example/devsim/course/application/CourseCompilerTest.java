package com.example.devsim.course.application;

import com.example.devsim.course.domain.CourseImageResolver;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.application.TaskPackageManifestBuilder;
import com.example.devsim.task.application.TaskYamlLoader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CourseCompilerTest {
    @TempDir Path directory;
    private CourseCompiler compiler;
    private Path source;
    private final AtomicInteger inspections = new AtomicInteger();

    @BeforeEach
    void setUp() throws Exception {
        compiler = compiler(CourseFixture.IMAGE);
        source = CourseFixture.source(directory.resolve("source"), "course-test", "first", "second");
    }

    private CourseCompiler compiler(String imageId) {
        var loader = new TaskYamlLoader();
        return new CourseCompiler(new CoursePackageValidator(CourseFixture.validator(), loader),
                new TaskPackageManifestBuilder(), loader, ref -> {
                    inspections.incrementAndGet();
                    return new CourseImageResolver.ImageLock(ref, imageId, "linux/amd64");
                });
    }

    @Test
    void reproducibleBuildPinsImagesPreservesSourcesAndDependencies() throws Exception {
        var original = new TaskPackageManifestBuilder().build(source);
        var first = compiler.build(source, directory.resolve("build-a"));
        var second = compiler.build(source, directory.resolve("build-b"));
        assertThat(first.manifest()).isEqualTo(second.manifest());
        assertThat(first.lock().sourceDigest()).isEqualTo(original.packageDigest());
        assertThat(new TaskPackageManifestBuilder().build(source)).isEqualTo(original);
        assertThat(Files.readString(first.directory().resolve("tasks/first/task.yaml"))).contains(CourseFixture.IMAGE);
        assertThat(Files.readString(first.directory().resolve("tasks/first/.devsim/task-source.yaml")))
                .isEqualTo(Files.readString(source.resolve("tasks/first/task.yaml")));
        assertThat(first.lock().lessons().get(1).dependsOn()).containsExactly("first");
        assertThat(first.lock().validationLevel()).isEqualTo("STATIC_ONLY");
        assertThat(inspections).hasValue(2);
    }

    @Test
    void compiledInputNeverResolvesMutableTagsAndTemporaryCopyIsCleaned() throws Exception {
        var built = compiler.build(source, directory.resolve("built"));
        int before = inspections.get();
        Path staging;
        try (var prepared = compiler.prepare(built.directory(), directory.resolve("work"))) {
            staging = prepared.directory();
            assertThat(prepared.manifest()).isEqualTo(built.manifest());
        }
        assertThat(staging).doesNotExist();
        assertThat(built.directory()).exists();
        assertThat(inspections).hasValue(before);
    }

    @Test
    void movedImageTagChangesPackageButNotSourceDigest() throws Exception {
        var first = compiler.build(source, directory.resolve("first"));
        var moved = compiler("sha256:" + "b".repeat(64)).build(source, directory.resolve("moved"));
        assertThat(first.lock().sourceDigest()).isEqualTo(moved.lock().sourceDigest());
        assertThat(first.manifest().packageDigest()).isNotEqualTo(moved.manifest().packageDigest());
    }

    @Test
    void tamperedBundleAndMalformedLockAreRejected() throws Exception {
        var built = compiler.build(source, directory.resolve("built"));
        Files.writeString(built.directory().resolve("learner-guide.md"), "tampered");
        assertCode(() -> compiler.verify(built.directory()), "COURSE_LOCK_INVALID");
        Files.writeString(built.directory().resolve("course.lock.json"), "{");
        assertCode(() -> compiler.verify(built.directory()), "COURSE_LOCK_INVALID");
    }

    @Test
    void reservedSourcePathsAreRejectedAndFailedBuildLeavesNoOutputOrStage() throws Exception {
        Files.createDirectories(source.resolve(".devsim"));
        Files.writeString(source.resolve(".devsim/fake"), "fake");
        assertCode(() -> compiler.build(source, directory.resolve("built")), "COURSE_RESERVED_PATH");
        assertThat(directory.resolve("built")).doesNotExist();
        try (var entries = Files.list(directory)) {
            assertThat(entries).noneMatch(path -> path.getFileName().toString().startsWith(".devsim-stage-"));
        }
    }

    @Test
    void outputCannotOverwriteSourceOrExistingDirectory() {
        assertCode(() -> compiler.build(source, source.resolve("build")), "COURSE_OUTPUT_INVALID");
        assertCode(() -> compiler.build(source, source), "COURSE_OUTPUT_INVALID");
    }

    @Test
    void nestedTaskDirectoriesAreRejectedBeforeCompiling() throws Exception {
        Path nested = source.resolve("tasks/first/second");
        Files.move(source.resolve("tasks/second"), nested);
        var course = (com.fasterxml.jackson.databind.node.ObjectNode) CourseFixture.JSON.readTree(Files.readString(source.resolve("course.json")));
        ((com.fasterxml.jackson.databind.node.ObjectNode) course.path("lessons").get(1)).put("taskDir", "tasks/first/second");
        Files.writeString(source.resolve("course.json"), CourseFixture.JSON.writeValueAsString(course));
        assertCode(() -> compiler.build(source, directory.resolve("built")), "COURSE_VALIDATION_FAILED");
    }

    @Test
    void unsupportedNetworkPolicyFailsClosed() throws Exception {
        Path task = source.resolve("tasks/first/task.yaml");
        Files.writeString(task, Files.readString(task).replace("outbound: none", "outbound: restricted, allowDomains: [example.com]"));
        assertCode(() -> compiler.build(source, directory.resolve("built")), "COURSE_CAPABILITY_UNSUPPORTED");
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable action, String code) {
        assertThatThrownBy(action).isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).code()).isEqualTo(code));
    }
}
