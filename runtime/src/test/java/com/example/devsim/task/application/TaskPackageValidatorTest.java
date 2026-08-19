package com.example.devsim.task.application;

import com.example.devsim.checker.domain.CheckerRegistry;
import com.example.devsim.checker.infrastructure.CommandExistsChecker;
import com.example.devsim.checker.infrastructure.FileContentChecker;
import com.example.devsim.checker.infrastructure.FileExistsChecker;
import com.example.devsim.checker.infrastructure.HttpRequestChecker;
import com.example.devsim.checker.infrastructure.PortListeningChecker;
import com.example.devsim.checker.infrastructure.ProcessRunningChecker;
import com.example.devsim.checker.infrastructure.RedisCommandChecker;
import com.example.devsim.checker.infrastructure.RedisConfigChecker;
import com.example.devsim.shared.error.ValidationIssue;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 校验管线测试：直接组装组件，无需 Spring 上下文（纯协议层）。 */
class TaskPackageValidatorTest {

    private final TaskPackageValidator validator = new TaskPackageValidator(
            new TaskYamlLoader(),
            new TaskSchemaValidator(),
            new TaskSemanticValidator(new CheckerRegistry(List.of(
                    new CommandExistsChecker(), new FileExistsChecker(), new FileContentChecker(),
                    new ProcessRunningChecker(), new PortListeningChecker(), new HttpRequestChecker(),
                    new RedisCommandChecker(), new RedisConfigChecker()))));

    private static final String VALID_MINIMAL = """
            apiVersion: simulator.dev/v1alpha1
            kind: Task
            metadata:
              id: demo-task
              version: 0.1.0
              title: Demo
              difficulty: beginner
            learning:
              objectives: [学会基础操作]
            environment:
              sandbox:
                image: simulator/java-dev:21
            steps:
              - id: step-one
                title: Step One
                objective: 目标可观察
                instructions: 做点什么
                completion:
                  all:
                    - check:
                        id: c1
                        type: command.exists
                        params: { command: bash }
            completion:
              requiredSteps: [step-one]
            """;

    @Test
    void minimalValidTaskPasses() {
        ValidationReport report = validator.validateYaml(VALID_MINIMAL);
        assertThat(report.render()).isEqualTo("OK — no issues");
        assertThat(report.isValid()).isTrue();
    }

    @Test
    void sampleRedisPackageValidates() {
        Path sample = Path.of("..", "task-packages", "redis-install-and-configure");
        ValidationReport report = validator.validatePackage(sample);
        assertThat(report.render()).as("sample package must validate clean").isEqualTo("OK — no issues");
    }

    @Test
    void schemaRejectsUnknownEnumValue() {
        ValidationReport report = validator.validateYaml(VALID_MINIMAL.replace("difficulty: beginner", "difficulty: easy"));
        assertThat(report.isValid()).isFalse();
        assertThat(report.byLayer("SCHEMA")).isNotEmpty();
    }

    @Test
    void schemaRejectsUnknownField() {
        ValidationReport report = validator.validateYaml(VALID_MINIMAL + "bogusField: true\n");
        assertThat(report.isValid()).isFalse();
        assertThat(report.byLayer("SCHEMA")).isNotEmpty();
    }

    @Test
    void syntaxErrorShortCircuits() {
        ValidationReport report = validator.validateYaml("apiVersion: [unclosed");
        assertThat(report.isValid()).isFalse();
        assertThat(report.byLayer("SYNTAX")).isNotEmpty();
        assertThat(report.byLayer("SCHEMA")).isEmpty();
    }

    @Test
    void semanticRejectsDependencyCycle() {
        String yaml = VALID_MINIMAL.replace(
                "    completion:\n      all:",
                "    dependsOn: [step-one]\n    completion:\n      all:");
        ValidationReport report = validator.validateYaml(yaml);
        assertThat(report.issues()).anyMatch(i -> i.code().equals("TASK_DEF_DEPENDENCY_CYCLE"));
    }

    @Test
    void semanticRejectsUnknownDependency() {
        String yaml = VALID_MINIMAL.replace(
                "    completion:\n      all:",
                "    dependsOn: [ghost-step]\n    completion:\n      all:");
        ValidationReport report = validator.validateYaml(yaml);
        assertThat(report.issues()).anyMatch(i -> i.code().equals("TASK_DEF_UNKNOWN_DEPENDENCY"));
    }

    @Test
    void semanticRejectsUnknownChecker() {
        String yaml = VALID_MINIMAL.replace("type: command.exists", "type: magic.unicorn");
        ValidationReport report = validator.validateYaml(yaml);
        assertThat(report.issues()).anyMatch(i -> i.code().equals("TASK_DEF_UNKNOWN_CHECKER"));
    }

    @Test
    void semanticRejectsOptionalRequiredStep() {
        String yaml = VALID_MINIMAL.replace("    instructions: 做点什么",
                "    instructions: 做点什么\n    optional: true");
        ValidationReport report = validator.validateYaml(yaml);
        assertThat(report.issues()).anyMatch(i -> i.code().equals("TASK_DEF_OPTIONAL_REQUIRED_STEP"));
    }

    @Test
    void semanticRejectsBadTimeout() {
        // Schema pattern accepts digits+unit; the huge value overflows Duration parsing.
        String yaml = VALID_MINIMAL.replace("params: { command: bash }",
                "timeout: 99999999999999999999m\n            params: { command: bash }");
        ValidationReport report = validator.validateYaml(yaml);
        assertThat(report.issues()).anyMatch(i -> i.code().equals("TASK_DEF_BAD_TIMEOUT"));
    }

    @Test
    void semanticRejectsMultiOperatorAssertion() {
        String yaml = VALID_MINIMAL.replace("params: { command: bash }",
                "params: { command: bash }\n            assertion: { equals: a, contains: b }");
        ValidationReport report = validator.validateYaml(yaml);
        assertThat(report.issues()).anyMatch(i -> i.code().equals("TASK_DEF_BAD_ASSERTION"));
    }

    @Test
    void issuesCarryFieldPaths() {
        String yaml = VALID_MINIMAL.replace("type: command.exists", "type: magic.unicorn");
        ValidationReport report = validator.validateYaml(yaml);
        assertThat(report.issues()).allSatisfy(i -> assertThat(i.path()).contains("c1"));
    }
}
