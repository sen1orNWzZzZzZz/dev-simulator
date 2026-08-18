package com.example.devsim.task.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Reset and cleanup behaviour of instances of this task. */
@JsonIgnoreProperties(ignoreUnknown = false)
public record LifecyclePolicy(Reset reset, Cleanup cleanup) {

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Reset(String mode, Boolean preserveTerminalHistory) {
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Cleanup(String onTimeout, String onCompletion, String retainDuration) {
    }
}
