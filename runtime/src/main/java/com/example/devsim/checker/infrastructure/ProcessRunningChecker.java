package com.example.devsim.checker.infrastructure;

import com.example.devsim.checker.domain.CheckContext;
import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.checker.domain.Checker;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/** process.running — a matching process is alive inside the workspace container. */
@Component
public class ProcessRunningChecker extends AbstractExecChecker implements Checker<ProcessRunningChecker.Params> {

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Params(String name, String user, Integer count) {
    }

    @Override
    public String type() {
        return "process.running";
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
        String name = safeToken(p.name(), "name");
        java.util.List<String> argv = new java.util.ArrayList<>(List.of("pgrep", "-f", "-a"));
        if (p.user() != null) {
            argv.add("-u");
            argv.add(safeToken(p.user(), "user"));
        }
        argv.add("--");
        argv.add(name);
        CheckResult base = execToStatus(ctx, argv,
                "Process running: " + name,
                "No process matching: " + name,
                name);
        if (p.count() != null && base.status() == com.example.devsim.checker.domain.CheckStatus.PASSED) {
            long actual = String.valueOf(base.actual()).lines().filter(l -> !l.isBlank()).count();
            if (actual != p.count()) {
                return CheckResult.failed("Process count mismatch for " + name, p.count(), actual, List.of());
            }
        }
        return base;
    }
}
