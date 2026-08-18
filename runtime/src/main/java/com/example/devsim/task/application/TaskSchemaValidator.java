package com.example.devsim.task.application;

import com.example.devsim.shared.error.ValidationIssue;
import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.List;
import java.util.Set;

/**
 * JSON Schema layer of task validation. The schema is the v1alpha1 contract shared with
 * the authoring UI (Monaco) and the Task Authoring Skill.
 */
@Component
public class TaskSchemaValidator {

    private final JsonSchema schema;

    public TaskSchemaValidator() {
        JsonSchemaFactory factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
        try (InputStream in = getClass().getResourceAsStream("/schemas/task-v1alpha1.json")) {
            if (in == null) {
                throw new IllegalStateException("schemas/task-v1alpha1.json missing from classpath");
            }
            this.schema = factory.getSchema(in);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Failed to load task schema", e);
        }
    }

    public List<ValidationIssue> validate(JsonNode taskTree) {
        Set<ValidationMessage> messages = schema.validate(taskTree);
        return messages.stream()
                .map(m -> ValidationIssue.schema(stripPrefix(m.getInstanceLocation().toString()), m.getMessage()))
                .toList();
    }

    private static String stripPrefix(String location) {
        if (location == null) return "";
        return location.startsWith("$") ? location.substring(1).replaceFirst("^\\.", "") : location;
    }
}
