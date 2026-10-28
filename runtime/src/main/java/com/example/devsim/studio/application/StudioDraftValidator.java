package com.example.devsim.studio.application;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.studio.domain.StudioDraft;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

@Component
public class StudioDraftValidator {
    public static String safePath(String path) {
        if (path == null || path.length() > 160 || !path.matches("[a-zA-Z0-9_./-]+")) throw invalid("Invalid relative file path");
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || Set.of(".", "..", "__proto__", "prototype", "constructor").contains(part)
                    || part.endsWith(".") || part.matches("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?")) {
                throw invalid("Unsafe file path: " + path);
            }
        }
        return path;
    }

    public void validate(StudioDraft draft) {
        if (draft == null || !"devsim.studio/v1".equals(draft.schemaVersion())) throw invalid("Unsupported Studio draft format");
        if (draft.id() == null || !draft.id().matches("[a-zA-Z0-9-]{1,80}")) throw invalid("Invalid draft ID");
        text(draft.title(), 80); text(draft.description(), 10000); text(draft.image(), 256);
        if (draft.taskKey() == null || !draft.taskKey().matches("[a-z0-9]+(-[a-z0-9]+)*") || draft.taskKey().length() > 80) throw invalid("Invalid task key");
        if (draft.version() == null || draft.version().length() > 80 || !draft.version().matches("(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)(-[0-9A-Za-z.-]+)?")) throw invalid("Invalid SemVer");
        if (draft.steps() == null || draft.steps().isEmpty() || draft.steps().size() > 100) throw invalid("Require 1–100 steps");
        Set<String> ids = new HashSet<>();
        for (var step : draft.steps()) {
            if (step == null || step.id() == null || !step.id().matches("[a-z0-9]+(-[a-z0-9]+)*") || step.id().length() > 80 || !ids.add(step.id())) throw invalid("Invalid or duplicate step ID");
            text(step.title(), 256); text(step.objective(), 2000); text(step.body(), 20000); text(step.hint(), 2000);
        }
        if (draft.files() == null || draft.files().isEmpty() || draft.files().size() > 50) throw invalid("Require 1–50 files");
        Set<String> paths = new HashSet<>();
        long bytes = 0;
        for (var file : draft.files()) {
            if (file == null || file.role() == null || !Set.of("starter", "test", "reference").contains(file.role()) || file.content() == null) throw invalid("Invalid file");
            String path = safePath(file.path()).toLowerCase(Locale.ROOT);
            if (paths.stream().anyMatch(existing -> existing.equals(path) || existing.startsWith(path + "/") || path.startsWith(existing + "/"))) throw invalid("Conflicting file paths");
            paths.add(path);
            int length = file.content().getBytes(StandardCharsets.UTF_8).length;
            if (length > 200_000) throw invalid("File exceeds 200 KB");
            bytes += length;
        }
        if (bytes > 1_000_000) throw invalid("Draft files exceed 1 MB");
        if (draft.checks() == null) throw invalid("checks is required");
        if (draft.expectedStdout() != null && draft.expectedStdout().length() > 16000) throw invalid("Expected output exceeds limit");
        if (draft.astRules() != null) {
            if (draft.astRules().size() > 50) throw invalid("Too many AST rules");
            for (var rule : draft.astRules()) {
                if (rule == null) throw invalid("Invalid AST rule");
                safePath(rule.path());
                if (rule.node() == null || !Set.of("FunctionDef", "AsyncFunctionDef", "ClassDef", "If", "For", "While", "Return", "Call", "Try", "Raise", "ListComp").contains(rule.node())
                        || rule.minimum() < 1 || rule.minimum() > 100 || (rule.name() != null && !rule.name().matches("[a-zA-Z_][a-zA-Z0-9_]{0,79}"))) throw invalid("Invalid AST rule");
            }
        }
    }

    private static void text(String value, int max) {
        if (value == null || value.isBlank() || value.length() > max) throw invalid("Missing or oversized text field");
    }
    private static ApiException invalid(String message) { return ApiException.badRequest("STUDIO_DRAFT_INVALID", message); }
}
