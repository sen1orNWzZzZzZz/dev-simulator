package com.example.devsim.verification.domain;

import java.util.List;

public record VerificationSpec(String specVersion, List<Goal> goals, String authorSuite) {
    public record Goal(String id, String title, String level, boolean required, List<String> checks) {}
}
