package com.example.devsim.course.application;

import com.example.devsim.shared.error.ValidationIssue;
import com.example.devsim.task.application.TaskPackageValidator;
import com.example.devsim.task.application.TaskYamlLoader;
import com.example.devsim.task.application.ValidationReport;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Static course validation; deliberately performs no Docker, database or publication work. */
@Service
public class CoursePackageValidator {

    private static final long MAX_MANIFEST_BYTES = 256 * 1024;
    private final ObjectMapper mapper = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private final TaskPackageValidator tasks;
    private final TaskYamlLoader taskLoader;
    private final JsonSchema schema;

    public CoursePackageValidator(TaskPackageValidator tasks, TaskYamlLoader taskLoader) {
        this.tasks = tasks;
        this.taskLoader = taskLoader;
        try (InputStream input = getClass().getResourceAsStream("/schemas/course-v1.json")) {
            if (input == null) {
                throw new IllegalStateException("schemas/course-v1.json missing from classpath");
            }
            schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(input);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load course schema", e);
        }
    }

    public ValidationReport validatePackage(Path directory) {
        List<ValidationIssue> issues = new ArrayList<>();
        try {
            Path root = directory.toRealPath();
            Path manifest = safePath(root, "course.json", issues);
            if (manifest == null) return new ValidationReport(issues);
            if (Files.size(manifest) > MAX_MANIFEST_BYTES) {
                issues.add(issue("SYNTAX", "COURSE_MANIFEST_TOO_LARGE", "course.json", "Manifest exceeds 256 KiB"));
                return new ValidationReport(issues);
            }
            JsonNode course = mapper.readTree(Files.readString(manifest));
            if (course == null) {
                issues.add(issue("SYNTAX", "COURSE_DEF_SYNTAX", "course.json", "Manifest must contain a JSON object"));
                return new ValidationReport(issues);
            }
            schema.validate(course).stream()
                    .sorted(java.util.Comparator.comparing(message -> message.getInstanceLocation().toString()))
                    .forEach(message -> issues.add(issue("SCHEMA", "COURSE_DEF_SCHEMA",
                            "course.json:" + message.getInstanceLocation(), message.getMessage())));
            if (!issues.isEmpty()) return new ValidationReport(issues);

            for (String guide : List.of("README.md", "teacher-guide.md", "learner-guide.md")) {
                Path file = safePath(root, guide, issues);
                if (file != null && !Files.isRegularFile(file)) {
                    issues.add(semantic("COURSE_GUIDE_INVALID", guide, "Expected a regular guide file"));
                }
            }
            Map<String, List<String>> graph = new LinkedHashMap<>();
            Set<Path> taskDirs = new HashSet<>();
            long minutes = 0;
            int index = 0;
            for (JsonNode lesson : course.path("lessons")) {
                String location = "course.json:lessons[" + index++ + "]";
                String id = lesson.path("id").asText();
                List<String> dependencies = new ArrayList<>();
                lesson.path("dependsOn").forEach(dependency -> dependencies.add(dependency.asText()));
                if (graph.putIfAbsent(id, dependencies) != null) {
                    issues.add(semantic("COURSE_DUPLICATE_LESSON", location + ".id", "Duplicate lesson: " + id));
                }
                minutes += lesson.path("estimatedMinutes").asLong();
                String relative = lesson.path("taskDir").asText();
                Path taskDir = safePath(root, relative, issues);
                if (taskDir == null) continue;
                if (!Files.isDirectory(taskDir)) {
                    issues.add(semantic("COURSE_TASK_DIR_INVALID", location + ".taskDir", "Expected a directory"));
                    continue;
                }
                if (!taskDirs.add(taskDir)) {
                    issues.add(semantic("COURSE_DUPLICATE_TASK_DIR", location + ".taskDir", "Task directory already referenced"));
                    continue;
                }
                Path taskYaml = safePath(root, relative + "/task.yaml", issues);
                if (taskYaml == null) continue;
                ValidationReport report = tasks.validatePackage(taskDir);
                report.issues().forEach(problem -> issues.add(new ValidationIssue(problem.layer(), problem.code(),
                        relative + "/task.yaml:" + problem.path(), problem.message())));
                if (report.isValid()) {
                    JsonNode task = taskLoader.readTree(Files.readString(taskYaml));
                    if (!id.equals(task.path("metadata").path("id").asText())) {
                        issues.add(semantic("COURSE_TASK_ID_MISMATCH", location + ".id",
                                "Lesson id must equal task metadata.id"));
                    }
                }
            }
            if (minutes != course.path("estimatedMinutes").asLong()) {
                issues.add(semantic("COURSE_DURATION_MISMATCH", "course.json:estimatedMinutes",
                        "Expected the sum of lesson durations: " + minutes));
            }
            for (Path taskDir : taskDirs) {
                if (taskDir.equals(root) || taskDirs.stream().anyMatch(other -> !other.equals(taskDir) && taskDir.startsWith(other))) {
                    issues.add(semantic("COURSE_TASK_DIR_OVERLAP", "course.json:lessons",
                            "Task directories must be separate subdirectories, without nesting"));
                }
            }
            validateGraph(graph, issues);
            if (course.has("goalMappings")) {
                Set<Integer> covered = new HashSet<>();
                for (JsonNode mapping : course.path("goalMappings")) {
                    int outcome = mapping.path("outcomeIndex").asInt();
                    String lessonId = mapping.path("lessonId").asText();
                    JsonNode lesson = null;
                    for (JsonNode candidate : course.path("lessons")) if (lessonId.equals(candidate.path("id").asText())) lesson = candidate;
                    if (outcome >= course.path("outcomes").size() || lesson == null) {
                        issues.add(semantic("COURSE_GOAL_REFERENCE_INVALID", "course.json:goalMappings", "Unknown outcome or lesson"));
                        continue;
                    }
                    try {
                        Path mappedTask = safePath(root, lesson.path("taskDir").asText(), issues);
                        if (mappedTask == null) continue;
                        var plan = com.example.devsim.verification.application.VerificationProtocol.readPlan(mappedTask);
                        String goalId = mapping.path("goalId").asText();
                        if (plan.goals().stream().noneMatch(goal -> goal.required() && goal.id().equals(goalId))) {
                            issues.add(semantic("COURSE_GOAL_REFERENCE_INVALID", "course.json:goalMappings", "Outcome must reference an existing required goal: " + goalId));
                        } else covered.add(outcome);
                    } catch (Exception missing) {
                        issues.add(semantic("COURSE_GOAL_REFERENCE_INVALID", "course.json:goalMappings", "Referenced lesson has no valid verification plan"));
                    }
                }
                if (covered.size() != course.path("outcomes").size()) issues.add(semantic("COURSE_OUTCOME_UNCOVERED", "course.json:goalMappings", "Every outcome needs a required goal mapping"));
            }
            Path conventionalTasks = root.resolve("tasks");
            if (Files.isDirectory(conventionalTasks)) {
                // Resolve before enumerating: a linked tasks directory must not escape the package.
                Path safeTasks = safePath(root, "tasks", issues);
                if (safeTasks != null) {
                    try (var children = Files.list(safeTasks)) {
                        for (Path child : children.sorted().toList()) {
                            if (Files.isRegularFile(child.resolve("task.yaml"))) {
                                Path checked = safePath(root, "tasks/" + child.getFileName(), issues);
                                if (checked != null && !taskDirs.contains(checked)) {
                                    issues.add(semantic("COURSE_TASK_UNLISTED", "tasks/" + child.getFileName(),
                                            "Task package is not listed in lessons"));
                                }
                            }
                        }
                    }
                }
            }
        } catch (IOException | java.nio.file.InvalidPathException e) {
            issues.add(issue("SYNTAX", "COURSE_PACKAGE_UNREADABLE", "course.json", e.getMessage()));
        }
        return new ValidationReport(List.copyOf(issues));
    }

    private static Path safePath(Path root, String relative, List<ValidationIssue> issues) {
        Path candidate = root.resolve(relative).normalize();
        try {
            if (!candidate.startsWith(root) || !candidate.toRealPath().startsWith(root)) {
                issues.add(issue("SECURITY", "COURSE_PATH_UNSAFE", relative, "Path escapes the course package"));
                return null;
            }
            return candidate.toRealPath();
        } catch (IOException e) {
            issues.add(semantic("COURSE_FILE_MISSING", relative, "Required package entry is missing or unreadable"));
            return null;
        }
    }

    private static void validateGraph(Map<String, List<String>> graph, List<ValidationIssue> issues) {
        Map<String, Integer> colors = new HashMap<>();
        for (var entry : graph.entrySet()) {
            for (String dependency : entry.getValue()) {
                if (!graph.containsKey(dependency)) {
                    issues.add(semantic("COURSE_DEPENDENCY_UNKNOWN", "course.json:lessons." + entry.getKey(),
                            "Unknown dependency: " + dependency));
                }
            }
        }
        for (String id : graph.keySet()) {
            if (hasCycle(id, graph, colors)) {
                issues.add(semantic("COURSE_DEPENDENCY_CYCLE", "course.json:lessons", "Lesson dependency graph has a cycle"));
                break;
            }
        }
    }

    private static boolean hasCycle(String id, Map<String, List<String>> graph, Map<String, Integer> colors) {
        if (colors.getOrDefault(id, 0) == 1) return true;
        if (colors.getOrDefault(id, 0) == 2) return false;
        colors.put(id, 1);
        for (String next : graph.getOrDefault(id, List.of())) {
            if (graph.containsKey(next) && hasCycle(next, graph, colors)) return true;
        }
        colors.put(id, 2);
        return false;
    }

    private static ValidationIssue semantic(String code, String path, String message) {
        return issue("SEMANTIC", code, path, message);
    }

    private static ValidationIssue issue(String layer, String code, String path, String message) {
        return new ValidationIssue(layer, code, path, message);
    }
}
