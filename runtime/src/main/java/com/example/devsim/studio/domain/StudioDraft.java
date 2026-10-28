package com.example.devsim.studio.domain;

import java.util.List;

/** Wire format shared with web/src/utils/studioDraft.ts. Acceptance rules are explicit. */
public record StudioDraft(String schemaVersion, String id, String title, String taskKey,
                          String version, String description, String image, List<Step> steps,
                          List<SourceFile> files, Checks checks, String updatedAt,
                          String expectedStdout, List<AstRule> astRules) {
    public record Step(String id, String title, String objective, String body, String hint) {}
    public record SourceFile(String path, String content, String role) {}
    public record Checks(boolean unit, boolean stdout, boolean ast) {}
    public record AstRule(String path, String node, String name, int minimum) {}
}
