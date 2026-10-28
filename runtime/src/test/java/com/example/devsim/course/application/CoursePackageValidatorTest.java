package com.example.devsim.course.application;

import com.example.devsim.checker.domain.CheckerRegistry;
import com.example.devsim.checker.infrastructure.CommandExistsChecker;
import com.example.devsim.task.application.TaskPackageValidator;
import com.example.devsim.task.application.TaskSchemaValidator;
import com.example.devsim.task.application.TaskSemanticValidator;
import com.example.devsim.task.application.TaskYamlLoader;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CoursePackageValidatorTest {

    @TempDir
    Path directory;
    private final ObjectMapper mapper = new ObjectMapper();
    private CoursePackageValidator validator;

    @BeforeEach
    void setUp() {
        TaskYamlLoader loader = new TaskYamlLoader();
        validator = new CoursePackageValidator(new TaskPackageValidator(loader, new TaskSchemaValidator(),
                new TaskSemanticValidator(new CheckerRegistry(List.of(new CommandExistsChecker())))), loader);
    }

    @Test
    void acceptsExistingCourseShapeAndOptionalDependencies() throws Exception {
        ObjectNode course = course("first", "second");
        ((ObjectNode) course.path("lessons").get(1)).putArray("dependsOn").add("first");
        save(course);

        assertThat(validator.validatePackage(directory).issues()).isEmpty();
    }

    @Test
    void rejectsUnknownFieldsRatherThanIgnoringUnsupportedFeatures() throws Exception {
        ObjectNode course = course("first");
        course.put("runArbitraryShell", "echo pass");
        save(course);

        assertCode("COURSE_DEF_SCHEMA");
    }

    @Test
    void rejectsDuplicateLessonsAndReusedDirectories() throws Exception {
        ObjectNode course = course("first", "second");
        ObjectNode second = (ObjectNode) course.path("lessons").get(1);
        second.put("id", "first");
        second.put("taskDir", "tasks/first");
        save(course);

        assertCode("COURSE_DUPLICATE_LESSON");
        assertCode("COURSE_DUPLICATE_TASK_DIR");
    }

    @Test
    void rejectsDurationThatDoesNotMatchLessons() throws Exception {
        ObjectNode course = course("first");
        course.put("estimatedMinutes", 31);
        save(course);

        assertCode("COURSE_DURATION_MISMATCH");
    }

    @Test
    void rejectsUnknownPrerequisiteAndCycles() throws Exception {
        ObjectNode course = course("first", "second");
        ((ObjectNode) course.path("lessons").get(0)).putArray("dependsOn").add("second").add("missing");
        ((ObjectNode) course.path("lessons").get(1)).putArray("dependsOn").add("first");
        save(course);

        assertCode("COURSE_DEPENDENCY_UNKNOWN");
        assertCode("COURSE_DEPENDENCY_CYCLE");
    }

    @Test
    void rejectsTaskPathsOutsideTheCourse() throws Exception {
        ObjectNode course = course("first");
        ((ObjectNode) course.path("lessons").get(0)).put("taskDir", "tasks/../../outside");
        save(course);

        assertCode("COURSE_PATH_UNSAFE");
    }

    @Test
    void requiresLessonIdsToMatchReferencedTaskIds() throws Exception {
        ObjectNode course = course("first");
        ((ObjectNode) course.path("lessons").get(0)).put("id", "different");
        save(course);

        assertCode("COURSE_TASK_ID_MISMATCH");
    }

    @Test
    void propagatesTaskValidationErrorsWithSourceLocation() throws Exception {
        save(course("first"));
        Files.writeString(directory.resolve("tasks/first/task.yaml"), "not-a-task: true");

        assertThat(validator.validatePackage(directory).issues())
                .anySatisfy(issue -> {
                    assertThat(issue.code()).isEqualTo("TASK_DEF_SCHEMA");
                    assertThat(issue.path()).startsWith("tasks/first/task.yaml:");
                });
    }

    @Test
    void detectsMissingGuidesAndUnlistedTaskPackages() throws Exception {
        ObjectNode course = course("first", "second");
        course.withArray("lessons").remove(1);
        course.put("estimatedMinutes", 30);
        save(course);
        Files.delete(directory.resolve("teacher-guide.md"));

        assertCode("COURSE_FILE_MISSING");
        assertCode("COURSE_TASK_UNLISTED");
    }

    @Test
    void malformedEmptyAndDuplicateKeyManifestsReturnIssues() throws Exception {
        for (String content : List.of("", "{", "{\"id\":\"first\",\"id\":\"second\"}")) {
            Files.writeString(directory.resolve("course.json"), content);
            assertThat(validator.validatePackage(directory).isValid()).isFalse();
        }
    }

    private void assertCode(String code) {
        assertThat(validator.validatePackage(directory).issues()).anyMatch(issue -> issue.code().equals(code));
    }

    private void save(ObjectNode course) throws Exception {
        Files.writeString(directory.resolve("course.json"), mapper.writeValueAsString(course));
    }

    private ObjectNode course(String... ids) throws Exception {
        for (String guide : List.of("README.md", "teacher-guide.md", "learner-guide.md")) {
            Files.writeString(directory.resolve(guide), "Course guide");
        }
        ObjectNode course = mapper.createObjectNode();
        course.put("schemaVersion", "devsim.course/v1");
        course.put("id", "course-smoke");
        course.put("version", "1.0.0");
        course.put("title", "Course smoke");
        course.put("description", "Course validation");
        course.put("audience", "Developers");
        course.putArray("prerequisites");
        course.putArray("outcomes").add("Verify bash exists");
        course.put("labImage", "simulator/java-dev:21");
        course.put("estimatedMinutes", ids.length * 30);
        var lessons = course.putArray("lessons");
        for (String id : ids) {
            var lesson = lessons.addObject();
            lesson.put("id", id);
            lesson.put("title", id);
            lesson.put("kind", "practice");
            lesson.put("taskDir", "tasks/" + id);
            lesson.put("estimatedMinutes", 30);
            Path task = directory.resolve("tasks/" + id);
            Files.createDirectories(task);
            Files.writeString(task.resolve("task.yaml"), """
                    apiVersion: simulator.dev/v1alpha1
                    kind: Task
                    metadata: {id: %s, version: 1.0.0, title: Check bash}
                    learning:
                      objectives: [Verify bash exists]
                    environment:
                      sandbox: {image: 'simulator/java-dev:21'}
                    steps:
                      - id: check-bash
                        title: Check bash
                        objective: Bash is available
                        instructions: Run the check
                        completion:
                          check:
                            id: bash-exists
                            type: command.exists
                            params: {command: bash}
                    completion:
                      requiredSteps: [check-bash]
                    """.formatted(id));
        }
        return course;
    }
}
