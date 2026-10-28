package com.example.devsim.checker.infrastructure;

import com.example.devsim.checker.domain.CheckContext;
import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.checker.domain.Checker;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

/** Executes the protected compiled course contract; learner requests cannot replace acceptance rules. */
@Component
public class PythonAcceptanceChecker implements Checker<PythonAcceptanceChecker.Params> {
    private static final String COMMAND = Base64.getEncoder().encodeToString("{\"operation\":\"acceptance\"}".getBytes(StandardCharsets.UTF_8));
    public record Params() {}
    @Override public String type() { return "python.acceptance"; }
    @Override public int apiVersion() { return 1; }
    @Override public Class<Params> parameterType() { return Params.class; }

    @Override
    public CheckResult execute(CheckContext context, Params params) {
        try {
            var result = context.sandbox().exec(List.of("python3", "-I", "/opt/devsim/workspace_agent.py", COMMAND), context.timeout(), context.maxOutputBytes());
            if (result.exitCode() == 124 || result.exitCode() == 137) return CheckResult.timeout("Python acceptance timed out", List.of()).withDuration(result.duration());
            if (result.exitCode() != 0 || result.truncated()) return CheckResult.error("Python acceptance bridge failed or output exceeded its limit", List.of()).withDuration(result.duration());
            var response = new ObjectMapper().readTree(result.stdout());
            if (response == null || response.has("error") || !response.path("data").isObject()) return CheckResult.error("Invalid Python acceptance response", List.of());
            var report = response.path("data");
            return switch (report.path("status").asText()) {
                case "PASSED" -> CheckResult.passed("Python acceptance passed", report).withDuration(result.duration());
                case "FAILED" -> CheckResult.failed("Python acceptance failed", "PASSED", report, List.of()).withDuration(result.duration());
                case "TIMEOUT" -> CheckResult.timeout("Python execution exceeded its deadline", List.of()).withDuration(result.duration());
                default -> CheckResult.error("Python acceptance infrastructure error", List.of()).withDuration(result.duration());
            };
        } catch (Exception failure) { return CheckResult.error("Python acceptance unavailable", List.of()); }
    }
}
