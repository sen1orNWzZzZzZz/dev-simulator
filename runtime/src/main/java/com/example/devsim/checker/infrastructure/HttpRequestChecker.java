package com.example.devsim.checker.infrastructure;

import com.example.devsim.checker.domain.CheckContext;
import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.checker.domain.Checker;
import com.example.devsim.sandbox.domain.SandboxExecutor.ExecResult;
import com.example.devsim.sandbox.domain.SandboxExecutor.SandboxException;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * http.request — issues one HTTP request from inside the workspace container via curl
 * and exposes "STATUS\nBODY" as the actual value for assertions (STATUS alone when
 * the body is empty), so the status code itself is assertable.
 */
@Component
public class HttpRequestChecker extends AbstractExecChecker implements Checker<HttpRequestChecker.Params> {

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Params(String method, String url, Map<String, String> headers, String body) {
    }

    @Override
    public String type() {
        return "http.request";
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
        String url = safeToken(p.url(), "url");
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw new IllegalArgumentException("Parameter 'url' must be http(s)");
        }
        String method = p.method() == null ? "GET" : p.method().toUpperCase();
        if (!method.matches("GET|POST|PUT|DELETE|HEAD|PATCH")) {
            throw new IllegalArgumentException("Unsupported method: " + method);
        }
        List<String> argv = new ArrayList<>(List.of(
                "curl", "-sS", "-o", "-", "-w", "\n%{http_code}",
                "-X", method, "--max-time", String.valueOf(Math.max(1, ctx.timeout().toSeconds()))));
        if (p.headers() != null) {
            p.headers().forEach((k, v) -> {
                argv.add("-H");
                argv.add(safeToken(k, "header name") + ": " + v);
            });
        }
        if (p.body() != null) {
            argv.add("--data-raw");
            argv.add(p.body());
        }
        argv.add(url);
        try {
            ExecResult r = ctx.sandbox().exec(argv, ctx.timeout(), ctx.maxOutputBytes());
            if (r.exitCode() != 0) {
                return CheckResult.error("HTTP request failed: " + abbreviate(r.stderr().trim()), List.of());
            }
            String out = r.stdout();
            int split = out.lastIndexOf('\n');
            String body = split >= 0 ? out.substring(0, split) : out;
            String status = split >= 0 ? out.substring(split + 1).trim() : "000";
            // 契约：actual = 状态码 + "\n" + 响应体（javadoc 的 "STATUS BODY"），
            // 状态码必须可断言（contains/equals "200"）；此前只回传 body，状态码丢失。
            String actual = body.isBlank() ? status : status + "\n" + body;
            return CheckResult.passed("HTTP " + status, actual)
                    .withEvidence(List.of(new com.example.devsim.checker.domain.Evidence(
                            "http", "HTTP " + method + " " + url + " -> " + status,
                            Map.of("status", status, "bodyPreview", abbreviate(body)),
                            com.example.devsim.checker.domain.Evidence.Sensitivity.PUBLIC, false)));
        } catch (SandboxException e) {
            return CheckResult.error("Sandbox exec failed: " + e.getMessage(), List.of());
        }
    }
}
