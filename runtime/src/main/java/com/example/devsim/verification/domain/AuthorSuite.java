package com.example.devsim.verification.domain;

import java.util.List;

public record AuthorSuite(String specVersion, int repetitions, int seed, List<Case> cases) {
    public record Case(String id, String kind, String setup, Expect expect) {}
    public record Expect(String status, List<String> failedChecks) {}
}
