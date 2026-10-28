package com.example.devsim.task.application;

import com.example.devsim.shared.error.ValidationIssue;
import com.example.devsim.task.domain.TaskDefinition;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Layered task-package validation pipeline: YAML syntax → JSON Schema → semantics.
 * Layers short-circuit: a package with syntax errors is not schema-validated.
 */
@Service
public class TaskPackageValidator {

    private static final String TASK_YAML = "task.yaml";

    private final TaskYamlLoader loader;
    private final TaskSchemaValidator schemaValidator;
    private final TaskSemanticValidator semanticValidator;

    public TaskPackageValidator(TaskYamlLoader loader, TaskSchemaValidator schemaValidator,
                                TaskSemanticValidator semanticValidator) {
        this.loader = loader;
        this.schemaValidator = schemaValidator;
        this.semanticValidator = semanticValidator;
    }

    public ValidationReport validatePackage(Path packageDir) {
        Path taskYaml = packageDir.resolve(TASK_YAML);
        if (!Files.isRegularFile(taskYaml)) {
            return new ValidationReport(List.of(
                    ValidationIssue.syntax(TASK_YAML, "Task package must contain " + TASK_YAML + " at its root")));
        }
        final String yaml;
        try {
            yaml = loader.readFile(taskYaml);
        } catch (IOException e) {
            return new ValidationReport(List.of(ValidationIssue.syntax(TASK_YAML, "Unreadable: " + e.getMessage())));
        }
        ValidationReport report = validateYaml(yaml);
        if (!report.isValid()) return report;
        try {
            var issues = com.example.devsim.verification.application.VerificationProtocol.validate(packageDir, loader.bind(loader.readTree(yaml)));
            return new ValidationReport(issues);
        } catch (IOException failure) {
            return new ValidationReport(List.of(ValidationIssue.syntax(TASK_YAML, "Cannot bind validated task")));
        }
    }

    public ValidationReport validateYaml(String yaml) {
        List<ValidationIssue> issues = new ArrayList<>();
        final JsonNode tree;
        try {
            tree = loader.readTree(yaml);
        } catch (IOException e) {
            return new ValidationReport(List.of(ValidationIssue.syntax("", abbreviate(e.getMessage()))));
        }
        issues.addAll(schemaValidator.validate(tree));
        if (!issues.isEmpty()) {
            return new ValidationReport(issues);
        }
        final TaskDefinition definition;
        try {
            definition = loader.bind(tree);
        } catch (Exception e) {
            return new ValidationReport(loader.bindingIssue(e));
        }
        issues.addAll(semanticValidator.validate(definition));
        return new ValidationReport(issues);
    }

    private static String abbreviate(String s) {
        return s.length() <= 300 ? s : s.substring(0, 300) + "…";
    }
}
