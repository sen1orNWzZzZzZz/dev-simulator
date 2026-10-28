package com.example.devsim.course.application;

import com.example.devsim.checker.domain.CheckerRegistry;
import com.example.devsim.checker.infrastructure.CommandExistsChecker;
import com.example.devsim.task.application.TaskPackageValidator;
import com.example.devsim.task.application.TaskSchemaValidator;
import com.example.devsim.task.application.TaskSemanticValidator;
import com.example.devsim.task.application.TaskYamlLoader;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

final class CourseFixture {
    static final String IMAGE = "sha256:" + "a".repeat(64);
    static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    static TaskPackageValidator validator() {
        return new TaskPackageValidator(new TaskYamlLoader(), new TaskSchemaValidator(),
                new TaskSemanticValidator(new CheckerRegistry(List.of(new CommandExistsChecker()))));
    }

    static Path source(Path root, String courseId, String... ids) throws Exception {
        Files.createDirectories(root);
        for (String guide : List.of("README.md", "teacher-guide.md", "learner-guide.md")) {
            Files.writeString(root.resolve(guide), "Course guide\n");
        }
        var course = JSON.createObjectNode();
        course.put("schemaVersion", "devsim.course/v1");
        course.put("id", courseId);
        course.put("version", "1.0.0");
        course.put("title", "Course smoke");
        course.put("description", "Course validation");
        course.put("audience", "Developers");
        course.putArray("prerequisites");
        course.putArray("outcomes").add("Verify bash exists");
        course.put("labImage", "simulator/java-dev:21");
        course.put("estimatedMinutes", ids.length * 30);
        var lessons = course.putArray("lessons");
        String previous = null;
        for (String id : ids) {
            var lesson = lessons.addObject();
            lesson.put("id", id);
            lesson.put("title", id);
            lesson.put("kind", "practice");
            lesson.put("taskDir", "tasks/" + id);
            lesson.put("estimatedMinutes", 30);
            if (previous != null) lesson.putArray("dependsOn").add(previous);
            previous = id;
            Path task = Files.createDirectories(root.resolve("tasks/" + id));
            Files.writeString(task.resolve("task.yaml"), """
                    apiVersion: simulator.dev/v1alpha1
                    kind: Task
                    metadata: {id: %s, version: 1.0.0, title: Check bash}
                    learning:
                      objectives: [Verify bash exists]
                    environment:
                      sandbox: {image: 'simulator/java-dev:21'}
                      network: {outbound: none}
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
        Files.writeString(root.resolve("course.json"), JSON.writeValueAsString(course));
        return root;
    }
}
