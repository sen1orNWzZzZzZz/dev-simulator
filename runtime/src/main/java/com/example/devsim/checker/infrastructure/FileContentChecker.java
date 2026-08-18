package com.example.devsim.checker.infrastructure;

import com.example.devsim.checker.domain.CheckContext;
import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.checker.domain.Checker;
import com.example.devsim.sandbox.domain.SandboxExecutor.ExecResult;
import com.example.devsim.sandbox.domain.SandboxExecutor.SandboxException;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * file.content — reads a bounded prefix of a file as the actual value.
 * The step's assertion then applies (equals/contains/matches/...).
 */
@Component
public class FileContentChecker extends AbstractExecChecker implements Checker<FileContentChecker.Params> {

    private static final long DEFAULT_MAX_BYTES = 64 * 1024;

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Params(String path, String encoding, Long maxBytes) {
    }

    @Override
    public String type() {
        return "file.content";
    }

    @Override
    public int apiVersion() {
        return 1;
    }

    @Override
    public Class<Params> parameterType() {
        return Params.class;
    }

    @Override
    public CheckResult execute(CheckContext ctx, Params p) {
        String path = safeToken(p.path(), "path");
        if (!path.startsWith("/")) {
            throw new IllegalArgumentException("Parameter 'path' must be absolute");
        }
        long maxBytes = p.maxBytes() == null ? DEFAULT_MAX_BYTES : Math.min(p.maxBytes(), ctx.maxOutputBytes());
        try {
            ExecResult r = ctx.sandbox().exec(List.of("head", "-c", String.valueOf(maxBytes), path),
                    ctx.timeout(), ctx.maxOutputBytes());
            if (r.exitCode() != 0) {
                return CheckResult.failed("Cannot read " + path, "readable file",
                        abbreviate((r.stderr().isBlank() ? r.stdout() : r.stderr()).trim()), List.of());
            }
            // PASSED here means "value collected"; the assertion decides the verdict.
            return CheckResult.passed("Read " + path + (r.truncated() ? " (truncated)" : ""), r.stdout());
        } catch (SandboxException e) {
            return CheckResult.error("Sandbox exec failed: " + e.getMessage(), List.of());
        }
    }
}
