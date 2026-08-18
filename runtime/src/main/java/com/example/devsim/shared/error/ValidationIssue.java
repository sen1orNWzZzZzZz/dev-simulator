package com.example.devsim.shared.error;

/**
 * A single validation problem, always carrying a field path (e.g. {@code steps[0].dependsOn})
 * so that authoring UIs and the CLI can point at the exact location.
 *
 * @param layer   validation layer: SYNTAX / SCHEMA / SEMANTIC / SECURITY / LINT
 * @param code    stable machine-readable code, TASK_DEF_* prefix
 * @param path    JSON-path-like field location, empty string for document-level issues
 * @param message human-readable explanation
 */
public record ValidationIssue(String layer, String code, String path, String message) {

    public static ValidationIssue syntax(String path, String message) {
        return new ValidationIssue("SYNTAX", "TASK_DEF_SYNTAX", path, message);
    }

    public static ValidationIssue schema(String path, String message) {
        return new ValidationIssue("SCHEMA", "TASK_DEF_SCHEMA", path, message);
    }

    public static ValidationIssue semantic(String code, String path, String message) {
        return new ValidationIssue("SEMANTIC", code, path, message);
    }

    @Override
    public String toString() {
        return "[" + layer + "] " + code + " at " + (path.isBlank() ? "<document>" : path) + ": " + message;
    }
}
