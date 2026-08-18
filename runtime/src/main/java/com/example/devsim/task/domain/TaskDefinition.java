package com.example.devsim.task.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * Versioned, immutable-once-published task definition. The declarative source of a
 * course task; holds no student runtime state.
 */
@JsonIgnoreProperties(ignoreUnknown = false)
public record TaskDefinition(
        String apiVersion,
        String kind,
        TaskMetadata metadata,
        LearningSpec learning,
        EnvironmentSpec environment,
        ObservabilitySpec observability,
        List<StepDefinition> steps,
        CompletionPolicy completion,
        AssistancePolicy assistance,
        LifecyclePolicy lifecycle) {
}
