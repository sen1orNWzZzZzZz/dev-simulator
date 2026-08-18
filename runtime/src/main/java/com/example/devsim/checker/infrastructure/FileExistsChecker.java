package com.example.devsim.checker.infrastructure;

import com.example.devsim.checker.domain.CheckContext;
import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.checker.domain.Checker;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/** file.exists — a file or directory exists inside the workspace container. */
@Component
public class FileExistsChecker extends AbstractExecChecker implements Checker<FileExistsChecker.Params> {

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Params(String path, String type) {

        /** file | dir | any (default any) */
        public String effectiveType() {
            return type == null ? "any" : type;
        }
    }

    @Override
    public String type() {
        return "file.exists";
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
        String flag = switch (p.effectiveType()) {
            case "file" -> "-f";
            case "dir" -> "-d";
            case "any" -> "-e";
            default -> throw new IllegalArgumentException("Parameter 'type' must be file|dir|any");
        };
        return execToStatus(ctx,
                List.of("test", flag, path),
                "Exists: " + path,
                "Missing: " + path,
                path);
    }
}
