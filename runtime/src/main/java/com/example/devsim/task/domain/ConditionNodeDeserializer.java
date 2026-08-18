package com.example.devsim.task.domain;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Deserializes a condition node by its single discriminating key:
 * {@code all} / {@code any} / {@code not} / {@code check}.
 */
public class ConditionNodeDeserializer extends JsonDeserializer<ConditionNode> {

    @Override
    public ConditionNode deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
        ObjectMapper mapper = (ObjectMapper) p.getCodec();
        JsonNode node = mapper.readTree(p);
        return fromNode(node, mapper, "completion");
    }

    static ConditionNode fromNode(JsonNode node, ObjectMapper mapper, String path) throws IOException {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException(path + ": condition must be an object with exactly one of all/any/not/check");
        }
        List<String> keys = new ArrayList<>();
        node.fieldNames().forEachRemaining(keys::add);
        if (keys.size() != 1) {
            throw new IllegalArgumentException(path + ": condition node must have exactly one operator, found " + keys);
        }
        String key = keys.get(0);
        return switch (key) {
            case "all" -> new ConditionNode.All(children(node.get("all"), mapper, path + ".all"));
            case "any" -> new ConditionNode.Any(children(node.get("any"), mapper, path + ".any"));
            case "not" -> new ConditionNode.Not(fromNode(node.get("not"), mapper, path + ".not"));
            case "check" -> new ConditionNode.Run(mapper.treeToValue(node.get("check"), CheckDefinition.class));
            default -> throw new IllegalArgumentException(path + ": unknown condition operator '" + key + "'");
        };
    }

    private static List<ConditionNode> children(JsonNode array, ObjectMapper mapper, String path) throws IOException {
        if (array == null || !array.isArray() || array.isEmpty()) {
            throw new IllegalArgumentException(path + ": expected a non-empty array of conditions");
        }
        List<ConditionNode> result = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) {
            result.add(fromNode(array.get(i), mapper, path + "[" + i + "]"));
        }
        return result;
    }
}
