package com.example.devsim.checker.infrastructure;

import com.example.devsim.checker.domain.CheckContext;
import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.checker.domain.Checker;
import com.example.devsim.sandbox.domain.SandboxExecutor.ExecResult;
import com.example.devsim.sandbox.domain.SandboxExecutor.SandboxException;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/** redis.config — reads one runtime config key via CONFIG GET. */
@Component
public class RedisConfigChecker extends AbstractExecChecker implements Checker<RedisConfigChecker.Params> {

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Params(String address, String key) {
    }

    @Override
    public String type() {
        return "redis.config";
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
        String key = safeToken(p.key(), "key");
        List<String> argv = RedisCommandChecker.redisCliArgv(new RedisCommandChecker.Params(p.address(), List.of("CONFIG", "GET", key)));
        try {
            ExecResult r = ctx.sandbox().exec(argv, ctx.timeout(), ctx.maxOutputBytes());
            String out = r.stdout().trim();
            CheckResult timeout = timeoutIfHardKill(ctx, r);
            if (timeout != null) {
                return timeout; // 与 RedisCommandChecker 一致：硬超时 ≠ 学员未达标
            }
            if (r.exitCode() != 0) {
                // 与 RedisCommandChecker 一致：Redis 不可达 = FAILED（学生未达标），平台故障才是 ERROR。
                String detail = r.stderr().isBlank() ? out : r.stderr().trim();
                return CheckResult.failed("Cannot read Redis config " + key, key, abbreviate(detail), List.of());
            }
            // redis-cli --no-raw 的数组输出形如 `1) "appendonly"\n2) "yes"`；
            // 取末元素后剥离编号与引号，同时兼容 --raw 的裸值输出。
            String[] lines = out.split("\\R");
            String actual = lines.length >= 2 ? lines[lines.length - 1].trim() : out;
            actual = actual.replaceFirst("^\\d+\\)\\s*", "");
            if (actual.length() >= 2 && actual.startsWith("\"") && actual.endsWith("\"")) {
                actual = actual.substring(1, actual.length() - 1);
            }
            return CheckResult.passed("CONFIG GET " + key + " = " + actual, actual)
                    .withEvidence(List.of(new com.example.devsim.checker.domain.Evidence(
                            "config", "Redis runtime config " + key,
                            java.util.Map.of("key", key, "value", actual),
                            com.example.devsim.checker.domain.Evidence.Sensitivity.PUBLIC, false)));
        } catch (SandboxException e) {
            return CheckResult.error("Sandbox exec failed: " + e.getMessage(), List.of());
        }
    }
}
