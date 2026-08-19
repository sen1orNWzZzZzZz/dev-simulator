package com.example.devsim.checker.infrastructure;

import com.example.devsim.checker.domain.CheckContext;
import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.checker.domain.CheckStatus;
import com.example.devsim.sandbox.domain.SandboxExecutor;
import com.example.devsim.sandbox.domain.SandboxExecutor.ExecResult;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RedisConfigChecker 的 CONFIG GET 输出解析：redis-cli --no-raw 会输出带编号与引号的
 * 数组形式（`1) "appendonly"\n2) "yes"`），必须剥离后得到裸值（M1 e2e 实测发现）。
 */
class RedisConfigCheckerTest {

    private final RedisConfigChecker checker = new RedisConfigChecker();

    private CheckContext ctxReturning(int exitCode, String stdout, String stderr) {
        SandboxExecutor stub = (argv, timeout, maxBytes) ->
                new ExecResult(exitCode, stdout, stderr, false, Duration.ofMillis(1));
        return new CheckContext(stub, Duration.ofSeconds(5), 64 * 1024, "inst", "step", "check");
    }

    @Test
    void parsesNumberedQuotedConfigGetReply() {
        CheckResult result = checker.execute(
                ctxReturning(0, "1) \"appendonly\"\n2) \"yes\"\n", ""),
                new RedisConfigChecker.Params("localhost:6379", "appendonly"));

        assertThat(result.status()).isEqualTo(CheckStatus.PASSED);
        assertThat(result.actual()).isEqualTo("yes");
    }

    @Test
    void toleratesRawConfigGetReply() {
        CheckResult result = checker.execute(
                ctxReturning(0, "appendonly\nno\n", ""),
                new RedisConfigChecker.Params("localhost:6379", "appendonly"));

        assertThat(result.status()).isEqualTo(CheckStatus.PASSED);
        assertThat(result.actual()).isEqualTo("no");
    }

    @Test
    void unreachableRedisIsFailedNotError() {
        CheckResult result = checker.execute(
                ctxReturning(1, "", "Could not connect to Redis at localhost:6379: Connection refused"),
                new RedisConfigChecker.Params("localhost:6379", "appendonly"));

        assertThat(result.status()).isEqualTo(CheckStatus.FAILED);
    }
}
