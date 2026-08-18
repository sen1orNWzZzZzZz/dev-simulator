package com.example.devsim.task.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = false)
public record LearningSpec(
        List<String> objectives,
        Prerequisites prerequisites) {

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Prerequisites(List<String> tasks, List<String> knowledge) {
    }
}
