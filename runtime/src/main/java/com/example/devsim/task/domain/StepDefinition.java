package com.example.devsim.task.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * A learning step. {@code objective} must describe an observable end state;
 * completion is expressed as a condition tree over registered checks.
 */
@JsonIgnoreProperties(ignoreUnknown = false)
public record StepDefinition(
        String id,
        String title,
        String objective,
        String instructions,
        List<String> dependsOn,
        Boolean optional,
        Integer order,
        ConditionNode completion,
        Feedback feedback,
        List<Hint> hints,
        StepAgentPolicy agent) {

    public boolean isOptional() {
        return Boolean.TRUE.equals(optional);
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Feedback(String onSuccess, String onFailure) {
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Hint(String id, HintWhen when, String level, String content) {

        @JsonIgnoreProperties(ignoreUnknown = false)
        public record HintWhen(Integer failedAttemptsGte, Integer afterSeconds) {
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record StepAgentPolicy(Boolean enabled, Permissions permissions) {

        @JsonIgnoreProperties(ignoreUnknown = false)
        public record Permissions(List<String> read, List<String> deny) {
        }
    }
}
