package com.example.devsim.studio.application;

import com.example.devsim.checker.domain.CheckerRegistry;
import com.example.devsim.checker.infrastructure.PythonAcceptanceChecker;
import com.example.devsim.sandbox.infrastructure.DockerClientFactory;
import com.example.devsim.studio.domain.StudioDraft;
import com.example.devsim.task.application.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

class StudioCompilerTest {
    @TempDir Path root;

    public static StudioDraft draft() {
        return new StudioDraft("devsim.studio/v1", "draft-1", "Python boundaries", "python-boundaries", "0.1.0", "Fix an empty input", "simulator/python:1",
                List.of(new StudioDraft.Step("fix", "Fix", "Handle empty inputs", "Read the test", "Check the divisor")),
                List.of(new StudioDraft.SourceFile("main.py", "def average(values):\n    return sum(values) / len(values)\n", "starter"),
                        new StudioDraft.SourceFile("test_main.py", "import unittest\nfrom main import average\nclass Tests(unittest.TestCase):\n    def test_empty(self): self.assertEqual(average([]), 0)\n", "test"),
                        new StudioDraft.SourceFile("reference/main.py", "def average(values):\n    if not values:\n        return 0\n    return sum(values) / len(values)\n", "reference")),
                new StudioDraft.Checks(true, false, true), "2026-10-28T00:00:00Z", null,
                List.of(new StudioDraft.AstRule("main.py", "If", null, 1)));
    }

    @Test void packageUsesExistingValidationAndKeepsReferenceOutsideStarter() throws Exception {
        var loader = new TaskYamlLoader();
        var validator = new TaskPackageValidator(loader, new TaskSchemaValidator(),
                new TaskSemanticValidator(new CheckerRegistry(List.of(new PythonAcceptanceChecker()))));
        var compiler = new StudioCompiler(new StudioDraftValidator(), validator, mock(DockerClientFactory.class), new ObjectMapper());
        compiler.writePackage(draft(), "sha256:" + "a".repeat(64), root);
        assertThat(validator.validatePackage(root).render()).isEqualTo("OK — no issues");
        assertThat(Files.readString(root.resolve("workspace.json"))).doesNotContain("reference/main.py");
        assertThat(root.resolve("workspace/starter/test_main.py")).doesNotExist();
        assertThat(root.resolve("ide-tests/test_main.py")).exists();
        assertThat(root.resolve("author/reference/main.py")).exists();
        assertThat(Files.readString(root.resolve("task.yaml"))).contains("python.acceptance", "sha256:");
    }

    @Test void rejectsTraversalCaseCollisionsAndConflictingDirectories() {
        for (String path : List.of("../secrets", "/etc/passwd", "a//b", "a/./b", "a\\b", "CON.py", "foo./bar")) {
            assertThatThrownBy(() -> StudioDraftValidator.safePath(path)).isInstanceOf(com.example.devsim.shared.error.ApiException.class);
        }
        var draft = draft();
        var bad = new StudioDraft(draft.schemaVersion(), draft.id(), draft.title(), draft.taskKey(), draft.version(), draft.description(), draft.image(), draft.steps(),
                List.of(new StudioDraft.SourceFile("src", "a", "starter"), new StudioDraft.SourceFile("SRC/main.py", "b", "test")), draft.checks(), draft.updatedAt(), null, null);
        assertThatThrownBy(() -> new StudioDraftValidator().validate(bad)).hasMessageContaining("Conflicting");
    }
}
