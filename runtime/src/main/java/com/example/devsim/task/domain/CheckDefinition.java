package com.example.devsim.task.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Map;

/**
 * One check invocation declared in YAML. YAML may only select a registered checker
 * type and its parameters — never embed host shell commands.
 *
 * @param assertion restricted assertion AST; null means "checker result status is authoritative"
 */
@JsonIgnoreProperties(ignoreUnknown = false)
public record CheckDefinition(
        String id,
        String type,
        Integer checkerVersion,
        TriggerPolicy trigger,
        String timeout,
        String failurePolicy,
        Map<String, Object> params,
        AssertionSpec assertion,
        EvidencePolicy evidence) {

    public int effectiveCheckerVersion() {
        return checkerVersion == null ? 1 : checkerVersion;
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record TriggerPolicy(String type, Integer intervalSeconds) {
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record EvidencePolicy(List<String> capture, Long maxBytes) {
    }
}
