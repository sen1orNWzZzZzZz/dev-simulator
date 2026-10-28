package com.example.devsim.studio.application;

import com.example.devsim.sandbox.infrastructure.DockerClientFactory;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.studio.domain.StudioDraft;
import com.example.devsim.task.application.TaskPackageValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/** Generates a regular task package, consumed by the existing artifact and verification pipeline. */
@Service
@Profile("!cli")
public class StudioCompiler {
    private final StudioDraftValidator drafts;
    private final TaskPackageValidator packages;
    private final DockerClientFactory docker;
    private final ObjectMapper mapper;
    public StudioCompiler(StudioDraftValidator drafts, TaskPackageValidator packages, DockerClientFactory docker, ObjectMapper mapper) {
        this.drafts = drafts; this.packages = packages; this.docker = docker; this.mapper = mapper;
    }
    public void compile(StudioDraft draft, Path root) throws IOException {
        drafts.validate(draft);
        if (draft.steps().size() > 50) throw invalid("Author verification currently supports at most 50 steps");
        if (!draft.checks().unit() && !draft.checks().stdout() && !draft.checks().ast()) throw invalid("Select at least one acceptance rule");
        if (draft.files().stream().noneMatch(file -> file.role().equals("starter") && file.path().equals("main.py"))) throw invalid("A starter main.py entrypoint is required");
        if (draft.checks().unit() && draft.files().stream().noneMatch(file -> file.role().equals("test") && file.path().endsWith(".py"))) throw invalid("Python unit tests are required");
        if (draft.checks().stdout() && draft.expectedStdout() == null) throw invalid("Set expectedStdout explicitly when stdout acceptance is selected");
        if (draft.checks().ast() && (draft.astRules() == null || draft.astRules().isEmpty())) throw invalid("Set astRules explicitly when AST acceptance is selected");
        if (draft.astRules() != null) for (var rule : draft.astRules()) {
            if (draft.files().stream().noneMatch(file -> file.role().equals("starter") && file.path().equals(rule.path()))) throw invalid("AST rules must target starter files");
        }
        if (draft.files().stream().noneMatch(file -> file.role().equals("reference") && file.path().equals("reference/main.py"))) throw invalid("A reference/main.py solution is required for author verification");
        String image;
        try {
            var inspected = docker.client().inspectImageCmd(draft.image()).exec();
            image = inspected.getId();
            if (!image.matches("sha256:[0-9a-f]{64}")) throw invalid("Image must resolve to an immutable ID");
        } catch (ApiException e) { throw e; }
        catch (Exception e) { throw invalid("Build the Python image locally before compiling: " + draft.image()); }
        writePackage(draft, image, root);
        var report = packages.validatePackage(root);
        if (!report.isValid()) throw new com.example.devsim.shared.error.TaskValidationException(report.issues());
    }

    void writePackage(StudioDraft draft, String image, Path root) throws IOException {
        Files.createDirectories(root.resolve("workspace/starter"));
        Files.createDirectories(root.resolve("ide-tests"));
        var visible = draft.files().stream().filter(file -> !"reference".equals(file.role())).map(file -> Map.of("path", file.path(), "role", file.role())).toList();
        var contract = new java.util.LinkedHashMap<String, Object>();
        contract.put("schemaVersion", "devsim.workspace/v1"); contract.put("entrypoint", "main.py"); contract.put("files", visible);
        contract.put("checks", draft.checks()); contract.put("expectedStdout", draft.expectedStdout()); contract.put("astRules", draft.astRules() == null ? List.of() : draft.astRules());
        json(root.resolve("workspace.json"), contract);
        for (var file : draft.files()) {
            String prefix = file.role().equals("starter") ? "workspace/starter/" : file.role().equals("test") ? "ide-tests/" : "author/";
            write(root.resolve(prefix + file.path()), file.content());
        }
        json(root.resolve("studio-source.json"), draft);
        var steps = new ArrayList<Map<String, Object>>();
        var goals = new ArrayList<Map<String, Object>>();
        String previous = null;
        for (var step : draft.steps()) {
            var item = new java.util.LinkedHashMap<String, Object>();
            String checkId = step.id() + "-acceptance";
            item.put("id", step.id()); item.put("title", step.title()); item.put("objective", step.objective()); item.put("instructions", step.body());
            item.put("hints", List.of(Map.of("id", step.id() + "-hint", "level", "conceptual", "content", step.hint())));
            item.put("completion", Map.of("check", Map.of("id", checkId, "type", "python.acceptance", "timeout", "40s", "params", Map.of(), "evidence", Map.of("maxBytes", 262144))));
            if (previous != null) item.put("dependsOn", List.of(previous));
            previous = step.id(); steps.add(item);
            goals.add(Map.of("id", step.id(), "title", step.title(), "level", "BEHAVIOR", "required", true, "checks", List.of(checkId)));
        }
        json(root.resolve("task.yaml"), Map.of("apiVersion", "simulator.dev/v1alpha1", "kind", "Task",
                "metadata", Map.of("id", draft.taskKey(), "version", draft.version(), "title", draft.title(), "description", draft.description()),
                "learning", Map.of("objectives", draft.steps().stream().map(StudioDraft.Step::objective).toList()),
                "environment", Map.of("sandbox", Map.of("image", image, "cpu", "1", "memory", "512Mi", "pids", 128, "timeout", "45m"),
                        "workspace", Map.of("template", "workspace/starter", "path", "/workspace"), "network", Map.of("outbound", "none")),
                "steps", steps, "completion", Map.of("requiredSteps", draft.steps().stream().map(StudioDraft.Step::id).toList())));
        json(root.resolve("verification.json"), Map.of("specVersion", "devsim.verification/v1", "goals", goals, "authorSuite", "tests/author-suite.json"));
        String reference = fixture(draft, null);
        write(root.resolve("tests/fixtures/reference.sh"), reference);
        write(root.resolve("tests/fixtures/negative-syntax.sh"), fixture(draft, "def (\n"));
        write(root.resolve("tests/fixtures/negative-indent.sh"), fixture(draft, "    unexpected_indent = 1\n"));
        var failed = draft.steps().stream().map(step -> step.id() + "-acceptance").toList();
        json(root.resolve("tests/author-suite.json"), Map.of("specVersion", "devsim.author-suite/v1", "repetitions", 3, "seed", 0, "cases", List.of(
                sample("initial", "INITIAL", null, "FAILED", List.of(failed.getFirst())),
                sample("reference", "REFERENCE", "tests/fixtures/reference.sh", "PASSED", List.of()),
                sample("negative-syntax", "NEGATIVE", "tests/fixtures/negative-syntax.sh", "FAILED", failed),
                sample("negative-indent", "NEGATIVE", "tests/fixtures/negative-indent.sh", "FAILED", failed))));
    }

    private String fixture(StudioDraft draft, String replacement) throws IOException {
        var files = new java.util.LinkedHashMap<String, String>();
        for (var file : draft.files()) if (file.role().equals("starter")) {
            String content = replacement != null && file.path().endsWith(".py") ? replacement
                    : draft.files().stream().filter(candidate -> candidate.role().equals("reference") && candidate.path().equals("reference/" + file.path()))
                        .map(StudioDraft.SourceFile::content).findFirst().orElse(file.content());
            files.put(file.path(), content);
        }
        String encoded = Base64.getEncoder().encodeToString(mapper.writeValueAsBytes(files));
        return "#!/bin/sh\nset -eu\npython3 -I - <<'PY'\nimport base64,json,pathlib\nfiles=json.loads(base64.b64decode('" + encoded
                + "'))\nfor name,content in files.items():\n p=pathlib.Path('/workspace')/name\n p.write_text(content,encoding='utf-8')\nPY\n";
    }
    private static Map<String, Object> sample(String id, String kind, String setup, String status, List<String> failed) {
        var sample = new java.util.LinkedHashMap<String, Object>();
        sample.put("id", id); sample.put("kind", kind); sample.put("setup", setup); sample.put("expect", Map.of("status", status, "failedChecks", failed));
        return sample;
    }
    private void json(Path file, Object value) throws IOException { write(file, mapper.writeValueAsString(value) + "\n"); }
    private static void write(Path file, String content) throws IOException { Files.createDirectories(file.getParent()); Files.writeString(file, content, StandardCharsets.UTF_8); }
    private static ApiException invalid(String message) { return ApiException.badRequest("STUDIO_COMPILE_INVALID", message); }
}
