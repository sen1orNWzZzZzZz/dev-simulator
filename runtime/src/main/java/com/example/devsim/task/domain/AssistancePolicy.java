package com.example.devsim.task.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/** Agent assistance policy. deny always wins over task-declared read. */
@JsonIgnoreProperties(ignoreUnknown = false)
public record AssistancePolicy(AgentPolicy agent) {

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record AgentPolicy(
            boolean enabled,
            String mode,
            List<Trigger> triggers,
            Permissions permissions,
            Behavior behavior) {

        @JsonIgnoreProperties(ignoreUnknown = false)
        public record Trigger(String type, Integer threshold) {
        }

        @JsonIgnoreProperties(ignoreUnknown = false)
        public record Permissions(List<String> read, List<String> deny) {
        }

        @JsonIgnoreProperties(ignoreUnknown = false)
        public record Behavior(String strategy, Boolean mayExecuteCommands, String maxHintLevel,
                               Integer revealAnswerAfterAttempts) {
        }
    }
}
