package com.example.devsim.task.domain;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import java.util.List;

/**
 * Completion condition tree. Deliberately not an expression language: a closed set of
 * combinators so the tree can be schema-validated, visualized and safely evaluated.
 */
@JsonDeserialize(using = ConditionNodeDeserializer.class)
public sealed interface ConditionNode {

    record All(List<ConditionNode> children) implements ConditionNode {
    }

    record Any(List<ConditionNode> children) implements ConditionNode {
    }

    record Not(ConditionNode child) implements ConditionNode {
    }

    record Run(CheckDefinition check) implements ConditionNode {
    }
}
