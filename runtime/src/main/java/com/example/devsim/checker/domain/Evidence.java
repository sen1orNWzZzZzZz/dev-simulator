package com.example.devsim.checker.domain;

import java.util.Map;

/**
 * Explainable evidence attached to a CheckResult. Subject to size limits and
 * redaction before being shown to students.
 *
 * @param kind command-output / file / http / metric / config / trace
 */
public record Evidence(
        String kind,
        String summary,
        Map<String, Object> payload,
        Sensitivity sensitivity,
        boolean redacted) {

    public enum Sensitivity { PUBLIC, STUDENT_PRIVATE, INSTRUCTOR, PLATFORM_SECRET }
}
