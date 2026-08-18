package com.example.devsim.task.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Display metadata; never participates in completion judgement.
 */
@JsonIgnoreProperties(ignoreUnknown = false)
public record TaskMetadata(
        String id,
        String version,
        String title,
        String description,
        java.util.List<String> tags,
        String difficulty,
        String estimatedDuration) {
}
