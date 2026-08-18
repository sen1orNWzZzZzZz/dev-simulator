package com.example.devsim.checker.infrastructure;

import com.example.devsim.checker.domain.CheckContext;
import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.checker.domain.Checker;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/** command.exists — is a command available inside the workspace container. */
@Component
public class CommandExistsChecker extends AbstractExecChecker implements Checker<CommandExistsChecker.Params> {

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Params(String command) {
    }

    @Override
    public String type() {
        return "command.exists";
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
        String command = safeToken(p.command(), "command");
        return execToStatus(ctx,
                List.of("sh", "-c", "command -v -- \"$1\"", "command-exists", command),
                "Command available: " + command,
                "Command not found: " + command,
                command);
    }
}
