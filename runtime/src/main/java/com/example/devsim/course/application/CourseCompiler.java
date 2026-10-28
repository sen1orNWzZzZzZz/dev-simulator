package com.example.devsim.course.application;

import com.example.devsim.course.domain.CourseImageResolver;
import com.example.devsim.course.domain.CourseLock;
import com.example.devsim.course.domain.CourseLock.LessonLock;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.application.PackageSnapshotFiles;
import com.example.devsim.task.application.TaskPackageManifestBuilder;
import com.example.devsim.task.application.TaskPackageManifestBuilder.Entry;
import com.example.devsim.task.application.TaskPackageManifestBuilder.PackageManifest;
import com.example.devsim.task.application.TaskYamlLoader;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Profile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Reproducible snapshot compiler. Generated runtime definitions pin images; original sources are retained. */
@Service
@Profile("!cli")
public class CourseCompiler {
    public static final String LOCK_FILE = "course.lock.json";
    private final CoursePackageValidator validator;
    private final TaskPackageManifestBuilder manifests;
    private final TaskYamlLoader loader;
    private final CourseImageResolver images;
    private final ObjectMapper mapper = new ObjectMapper();

    public CourseCompiler(CoursePackageValidator validator, TaskPackageManifestBuilder manifests,
                          TaskYamlLoader loader, CourseImageResolver images) {
        this.validator = validator;
        this.manifests = manifests;
        this.loader = loader;
        this.images = images;
    }

    /** The caller owns a temporary frozen package and must close it after import. Accepts source or compiled input. */
    public CompiledCourse prepare(Path source, Path workRoot) throws IOException {
        Path root = source.toRealPath();
        rejectLinks(root);
        PackageManifest input = manifests.build(root);
        Path staging = PackageSnapshotFiles.temporary(workRoot);
        boolean complete = false;
        try {
            PackageSnapshotFiles.copy(root, staging, input);
            PackageSnapshotFiles.verify(staging, input);
            if (!input.equals(manifests.build(root))) {
                throw ApiException.badRequest("PACKAGE_SOURCE_CHANGED", "Course changed while its snapshot was being copied");
            }
            if (!Files.exists(staging.resolve(LOCK_FILE))) {
                compileSnapshot(staging, input.packageDigest());
            }
            CompiledCourse verified = verify(staging);
            CompiledCourse result = new CompiledCourse(staging, verified.lock(), verified.manifest(), true);
            complete = true;
            return result;
        } finally {
            if (!complete) PackageSnapshotFiles.deleteTemporary(staging);
        }
    }

    /** Build into a new directory on the same filesystem, installing the complete bundle atomically. */
    public CompiledCourse build(Path source, Path output) throws IOException {
        Path root = source.toRealPath();
        Path target = output.toAbsolutePath().normalize();
        if (target.startsWith(root) || Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw ApiException.badRequest("COURSE_OUTPUT_INVALID", "Output must be a new directory outside the source course");
        }
        Files.createDirectories(target.getParent());
        if (target.getParent().toRealPath().resolve(target.getFileName()).startsWith(root)) {
            throw ApiException.badRequest("COURSE_OUTPUT_INVALID", "Output resolves inside the source course");
        }
        try (CompiledCourse result = prepare(root, target.getParent())) {
            Files.move(result.directory(), target, StandardCopyOption.ATOMIC_MOVE);
            return new CompiledCourse(target, result.lock(), result.manifest(), false);
        }
    }

    private void compileSnapshot(Path directory, String sourceDigest) throws IOException {
        requireValid(directory);
        try (var files = Files.walk(directory)) {
            if (files.anyMatch(path -> directory.relativize(path).toString().replace('\\', '/').matches("(^|.*/)\\.devsim(/.*)?"))) {
                throw ApiException.badRequest("COURSE_RESERVED_PATH", "The .devsim namespace is reserved for compiled sources");
            }
        }
        ObjectNode course = (ObjectNode) mapper.readTree(Files.readString(directory.resolve("course.json")));
        TreeMap<String, CourseImageResolver.ImageLock> locked = new TreeMap<>();
        resolve(course.path("labImage").asText(), locked);
        for (JsonNode lesson : course.path("lessons")) {
            ObjectNode task = (ObjectNode) loader.readTree(Files.readString(directory.resolve(lesson.path("taskDir").asText()).resolve("task.yaml")));
            checkSupported(task);
            resolve(task.path("environment").path("sandbox").path("image").asText(), locked);
        }
        if (locked.values().stream().map(CourseImageResolver.ImageLock::platform).distinct().count() != 1) {
            throw ApiException.badRequest("COURSE_IMAGE_PLATFORM_MISMATCH", "All images must target the same platform");
        }
        Path originalCourse = directory.resolve(".devsim/course-source.json");
        Files.createDirectories(originalCourse.getParent());
        Files.copy(directory.resolve("course.json"), originalCourse);
        course.put("labImage", locked.get(course.path("labImage").asText()).imageId());
        write(directory.resolve("course.json"), course);
        for (JsonNode lesson : course.path("lessons")) {
            Path taskDir = directory.resolve(lesson.path("taskDir").asText());
            Path authored = taskDir.resolve(".devsim/task-source.yaml");
            Files.createDirectories(authored.getParent());
            Files.copy(taskDir.resolve("task.yaml"), authored);
            ObjectNode task = (ObjectNode) loader.readTree(Files.readString(authored));
            pin(task, locked);
            write(taskDir.resolve("task.yaml"), task);
        }
        PackageManifest content = manifests.build(directory);
        CourseLock lock = new CourseLock(CourseLock.SPEC, CourseLock.COMPILER, CourseLock.STATIC_ONLY,
                course.path("id").asText(), course.path("version").asText(), sourceDigest,
                content.packageDigest(), content.entries(), List.copyOf(locked.values()), lessons(directory, course));
        write(directory.resolve(LOCK_FILE), mapper.valueToTree(lock));
    }

    /** Validate an already frozen bundle without resolving mutable tags or consulting the database. */
    public CompiledCourse verify(Path directory) throws IOException {
        rejectLinks(directory);
        requireValid(directory);
        try {
            if (Files.size(directory.resolve(LOCK_FILE)) > 2 * 1024 * 1024) throw invalid("Lock exceeds 2 MiB");
            CourseLock lock = mapper.readValue(Files.readString(directory.resolve(LOCK_FILE)), CourseLock.class);
            if (!CourseLock.SPEC.equals(lock.specVersion()) || !CourseLock.COMPILER.equals(lock.compilerVersion())
                    || !CourseLock.STATIC_ONLY.equals(lock.validationLevel())) {
                throw invalid("Unsupported lock format or validation level");
            }
            PackageManifest full = manifests.build(directory);
            List<Entry> content = full.entries().stream().filter(entry -> !LOCK_FILE.equals(entry.path())).toList();
            if (!content.equals(lock.files()) || !TaskPackageManifestBuilder.digestOf(content).equals(lock.contentDigest())) {
                throw invalid("Compiled files do not match the locked content digest");
            }
            ObjectNode course = (ObjectNode) mapper.readTree(Files.readString(directory.resolve("course.json")));
            if (!course.path("id").asText().equals(lock.courseId()) || !course.path("version").asText().equals(lock.version())
                    || !lessons(directory, course).equals(lock.lessons())) {
                throw invalid("Course or task references differ from their lock");
            }
            Map<String, CourseImageResolver.ImageLock> mapping = new HashMap<>();
            for (var image : lock.images()) {
                if (!image.imageId().matches("sha256:[0-9a-f]{64}") || image.platform().isBlank()
                        || mapping.putIfAbsent(image.reference(), image) != null) {
                    throw invalid("Image locks must have unique references and content-addressed IDs");
                }
            }
            ObjectNode authoredCourse = (ObjectNode) mapper.readTree(Files.readString(directory.resolve(".devsim/course-source.json")));
            if (mapping.values().stream().map(CourseImageResolver.ImageLock::platform).distinct().count() != 1) {
                throw invalid("Image platforms must match");
            }
            authoredCourse.put("labImage", requiredImage(mapping, authoredCourse.path("labImage").asText()).imageId());
            if (!course.equals(authoredCourse)) throw invalid("Compiled course differs from its authored source");
            Map<String, String> sourceFiles = new HashMap<>();
            sourceFiles.put("course.json", ".devsim/course-source.json");
            for (JsonNode lesson : course.path("lessons")) {
                String path = lesson.path("taskDir").asText();
                ObjectNode authored = (ObjectNode) loader.readTree(Files.readString(directory.resolve(path + "/.devsim/task-source.yaml")));
                pin(authored, mapping);
                JsonNode effective = loader.readTree(Files.readString(directory.resolve(path + "/task.yaml")));
                checkSupported(effective);
                if (!authored.equals(effective)) throw invalid("Runtime task differs from its authored source");
                sourceFiles.put(path + "/task.yaml", path + "/.devsim/task-source.yaml");
            }
            List<Entry> originals = new ArrayList<>();
            for (Entry entry : content) {
                if (entry.path().matches("(^|.*/)\\.devsim(/.*)?")) continue;
                Path original = directory.resolve(sourceFiles.getOrDefault(entry.path(), entry.path()));
                originals.add(new Entry(entry.path(), Files.size(original), TaskPackageManifestBuilder.sha256(original)));
            }
            if (!TaskPackageManifestBuilder.digestOf(originals).equals(lock.sourceDigest())) {
                throw invalid("Original sources do not match their source digest");
            }
            return new CompiledCourse(directory, lock, full, false);
        } catch (IOException | IllegalArgumentException | NullPointerException | ClassCastException e) {
            throw invalid("Invalid or unreadable course lock fields");
        }
    }

    private List<LessonLock> lessons(Path directory, JsonNode course) throws IOException {
        List<LessonLock> results = new ArrayList<>();
        for (JsonNode lesson : course.path("lessons")) {
            Path taskDir = directory.resolve(lesson.path("taskDir").asText());
            JsonNode task = loader.readTree(Files.readString(taskDir.resolve("task.yaml")));
            List<String> prerequisites = new ArrayList<>();
            lesson.path("dependsOn").forEach(value -> prerequisites.add(value.asText()));
            results.add(new LessonLock(lesson.path("id").asText(), task.path("metadata").path("version").asText(),
                    lesson.path("taskDir").asText(), manifests.build(taskDir).packageDigest(), List.copyOf(prerequisites)));
        }
        return List.copyOf(results);
    }

    private void resolve(String reference, Map<String, CourseImageResolver.ImageLock> mapping) {
        mapping.computeIfAbsent(reference, images::resolve);
    }

    private static CourseImageResolver.ImageLock requiredImage(Map<String, CourseImageResolver.ImageLock> mapping, String reference) {
        var image = mapping.get(reference);
        if (image == null) throw invalid("An authored image is missing from the lock");
        return image;
    }

    private static void pin(ObjectNode task, Map<String, CourseImageResolver.ImageLock> mapping) {
        ObjectNode sandbox = (ObjectNode) task.path("environment").path("sandbox");
        sandbox.put("image", requiredImage(mapping, sandbox.path("image").asText()).imageId());
    }

    private static void checkSupported(JsonNode task) {
        if (task.path("environment").path("services").size() != 0
                || "restricted".equals(task.path("environment").path("network").path("outbound").asText())) {
            throw ApiException.badRequest("COURSE_CAPABILITY_UNSUPPORTED", "Compiled courses currently support one container and network none/open only");
        }
    }

    private void requireValid(Path directory) {
        var report = validator.validatePackage(directory);
        if (!report.isValid()) {
            throw new ApiException("COURSE_VALIDATION_FAILED", org.springframework.http.HttpStatus.BAD_REQUEST,
                    "Course static validation failed", Map.of("issues", report.issues()));
        }
    }

    private static void rejectLinks(Path root) throws IOException {
        try (var paths = Files.walk(root)) {
            var iterator = paths.iterator();
            int count = 0;
            while (iterator.hasNext()) {
                Path path = iterator.next();
                if (++count > TaskPackageManifestBuilder.DEFAULT_MAX_FILES * 4) {
                    throw ApiException.badRequest("COURSE_PATH_LIMIT", "Course contains too many filesystem entries");
                }
                if (Files.isSymbolicLink(path)
                        || (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))) {
                    throw ApiException.badRequest("COURSE_PATH_UNSAFE", "Course bundles may only contain regular files and directories");
                }
            }
        }
    }

    private void write(Path file, JsonNode value) throws IOException {
        Files.writeString(file, mapper.writeValueAsString(sorted(value)) + "\n");
    }

    private JsonNode sorted(JsonNode node) {
        if (node.isObject()) {
            ObjectNode object = mapper.createObjectNode();
            var fields = new TreeMap<String, JsonNode>();
            node.fields().forEachRemaining(entry -> fields.put(entry.getKey(), entry.getValue()));
            fields.forEach((key, value) -> object.set(key, sorted(value)));
            return object;
        }
        if (node.isArray()) {
            var array = mapper.createArrayNode();
            node.forEach(value -> array.add(sorted(value)));
            return array;
        }
        return node;
    }

    private static ApiException invalid(String message) {
        return ApiException.badRequest("COURSE_LOCK_INVALID", message);
    }

    public record CompiledCourse(Path directory, CourseLock lock, PackageManifest manifest,
                                 boolean temporary) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            if (temporary) PackageSnapshotFiles.deleteTemporary(directory);
        }
    }
}
