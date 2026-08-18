package com.example.devsim.task.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Map;

/**
 * Restricted assertion AST node. Exactly one operator is expected per node;
 * the AssertionEngine rejects nodes with zero or multiple operators set.
 */
@JsonIgnoreProperties(ignoreUnknown = false)
public record AssertionSpec(
        Object equals,
        Object contains,
        String matches,
        Number greaterThan,
        Between between,
        JsonPathAssertion jsonPath,
        RowCount rows) {

    /** Operator names present (non-null) on this node. */
    public List<String> activeOperators() {
        java.util.List<String> ops = new java.util.ArrayList<>();
        if (equals != null) ops.add("equals");
        if (contains != null) ops.add("contains");
        if (matches != null) ops.add("matches");
        if (greaterThan != null) ops.add("greaterThan");
        if (between != null) ops.add("between");
        if (jsonPath != null) ops.add("jsonPath");
        if (rows != null) ops.add("rows");
        return ops;
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Between(Number min, Number max) {
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record JsonPathAssertion(String path, Object equals, Object contains) {
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record RowCount(Integer min, Integer max) {
    }
}
