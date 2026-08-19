package com.example.devsim.task.application;

import com.example.devsim.shared.error.ValidationIssue;
import com.example.devsim.task.domain.TaskDefinition;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads task.yaml as a tree (for schema validation) and binds it to the domain model.
 * Unknown fields are rejected — {@code additionalProperties: false} at the binding layer.
 */
@Component
public class TaskYamlLoader {

    private final ObjectMapper yamlMapper = new ObjectMapper(new YAMLFactory())
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);

    public JsonNode readTree(String yaml) throws IOException {
        return yamlMapper.readTree(yaml);
    }

    public TaskDefinition bind(JsonNode tree) throws IOException {
        return yamlMapper.treeToValue(tree, TaskDefinition.class);
    }

    /** Binds a stored release snapshot (JSON string) back to the domain model. */
    public TaskDefinition bindFromJson(String definitionJson) throws IOException {
        return yamlMapper.readValue(definitionJson, TaskDefinition.class);
    }

    public String readFile(Path taskYaml) throws IOException {
        return Files.readString(taskYaml);
    }

    /** Best-effort field path for a Jackson binding failure. */
    public List<ValidationIssue> bindingIssue(Exception e) {
        List<ValidationIssue> issues = new ArrayList<>();
        String path = "";
        if (e instanceof com.fasterxml.jackson.databind.JsonMappingException jme && jme.getPath() != null && !jme.getPath().isEmpty()) {
            StringBuilder sb = new StringBuilder();
            jme.getPath().forEach(ref -> {
                if (ref.getFieldName() != null) {
                    if (sb.length() > 0) sb.append('.');
                    sb.append(ref.getFieldName());
                } else {
                    sb.append('[').append(ref.getIndex()).append(']');
                }
            });
            path = sb.toString();
        }
        issues.add(ValidationIssue.syntax(path, e.getMessage() == null ? e.toString() : abbreviate(e.getMessage())));
        return issues;
    }

    private static String abbreviate(String s) {
        return s.length() <= 300 ? s : s.substring(0, 300) + "…";
    }
}
