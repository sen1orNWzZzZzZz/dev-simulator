package com.example.devsim.task.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * Student-lab observability declaration (the platform plane is always on independently).
 * Compiled at runtime into resource attributes, sampling policy and student visibility.
 */
@JsonIgnoreProperties(ignoreUnknown = false)
public record ObservabilitySpec(
        boolean enabled,
        String serviceName,
        String visibility,
        LogCaptureSpec logs,
        TraceCaptureSpec traces,
        List<String> dashboards) {

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record LogCaptureSpec(List<String> capture, String minLevel, String maxBytesPerMinute) {
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record TraceCaptureSpec(Boolean enabled, String exporter, Double sampleRate, AutoInstrument autoInstrument) {

        @JsonIgnoreProperties(ignoreUnknown = false)
        public record AutoInstrument(Boolean java) {
        }
    }
}
