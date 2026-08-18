package com.example.devsim.task.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/** Overall task completion: all required steps plus finalChecks. */
@JsonIgnoreProperties(ignoreUnknown = false)
public record CompletionPolicy(
        List<String> requiredSteps,
        List<CheckDefinition> finalChecks) {
}
