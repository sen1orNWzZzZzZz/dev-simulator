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

/**
 * redis.command — executes a read-only / whitelisted Redis command against an address
 * reachable from the workspace container (typically the companion redis service).
 */
@Component
public class RedisCommandChecker extends AbstractExecChecker implements Checker<RedisCommandChecker.Params> {

    /** Read-only commands only; anything mutating must never reach the lab from a checker. */
    private static final java.util.Set<String> READ_ONLY = java.util.Set.of(
            "PING", "GET", "EXISTS", "TYPE", "TTL", "STRLEN", "HLEN", "HGET", "HGETALL",
            "SMEMBERS", "SISMEMBER", "LRANGE", "LLEN", "ZRANGE", "ZCARD", "INFO", "DBSIZE",
            "CONFIG", "ECHO", "TIME", "SCARD", "KEYS", "SCAN");

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Params(String address, List<String> command) {
    }

    @Override
    public String type() {
        return "redis.command";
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
        List<String> argv = redisCliArgv(p);
        String verb = p.command().get(0).toUpperCase();
        if (!READ_ONLY.contains(verb)) {
            return CheckResult.error("Redis command not allowed from checker: " + verb, List.of());
        }
        try {
            ExecResult r = ctx.sandbox().exec(argv, ctx.timeout(), ctx.maxOutputBytes());
            String out = r.stdout().trim();
            CheckResult timeout = timeoutIfHardKill(ctx, r);
            if (timeout != null) {
                return timeout; // 硬超时是平台问题，区别于"redis 未就绪"的 FAILED
            }
            if (r.exitCode() != 0) {
                // redis-cli 退出非零（连不上、未安装、命令被拒绝）= 学生目标未达成，不是平台故障。
                // 平台层故障经 SandboxException → ERROR，与 FAILED 严格区分（docs §8.1）。
                String detail = r.stderr().isBlank() ? out : r.stderr().trim();
                return CheckResult.failed("Redis " + verb + " did not succeed",
                        verb + " success", abbreviate(detail), List.of());
            }
            return CheckResult.passed("Redis " + verb + " -> " + abbreviate(out), out);
        } catch (SandboxException e) {
            return CheckResult.error("Sandbox exec failed: " + e.getMessage(), List.of());
        }
    }

    static List<String> redisCliArgv(Params p) {
        if (p.address() == null || !p.address().matches("^[a-zA-Z0-9.-]+:\\d+$")) {
            throw new IllegalArgumentException("Parameter 'address' must be host:port");
        }
        if (p.command() == null || p.command().isEmpty()) {
            throw new IllegalArgumentException("Parameter 'command' must be a non-empty argv list");
        }
        String[] hp = p.address().split(":");
        List<String> argv = new ArrayList<>(List.of("redis-cli", "-h", hp[0], "-p", hp[1], "--no-raw"));
        p.command().forEach(arg -> argv.add(safeToken(arg, "command")));
        return argv;
    }
}
