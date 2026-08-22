package com.example.devsim.checker.infrastructure;

import com.example.devsim.checker.domain.CheckContext;
import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.checker.domain.CheckStatus;
import com.example.devsim.sandbox.domain.SandboxExecutor;
import com.example.devsim.sandbox.domain.SandboxExecutor.ExecResult;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * HttpRequestChecker 的 actual 契约：状态码 + "\n" + 响应体——状态码本身必须
 * 可断言（debug-playground 的 contains "200" 曾因只回传 body 而误 FAILED）。
 */
class HttpRequestCheckerTest {

    private final HttpRequestChecker checker = new HttpRequestChecker();

    private CheckContext ctxReturning(int exitCode, String stdout, String stderr) {
        SandboxExecutor stub = (argv, timeout, maxBytes) ->
                new ExecResult(exitCode, stdout, stderr, false, Duration.ofMillis(1));
        return new CheckContext(stub, Duration.ofSeconds(5), 64 * 1024, "inst", "step", "check");
    }

    @Test
    void actualStartsWithStatusCodeFollowedByBody() {
        CheckResult result = checker.execute(
                ctxReturning(0, "<html>directory listing</html>\n200", ""),
                new HttpRequestChecker.Params("GET", "http://127.0.0.1:8080/", null, null));

        assertThat(result.status()).isEqualTo(CheckStatus.PASSED);
        assertThat(result.actual()).isEqualTo("200\n<html>directory listing</html>");
        assertThat(result.summary()).isEqualTo("HTTP 200");
    }

    @Test
    void emptyBodyActualIsStatusAlone() {
        CheckResult result = checker.execute(
                ctxReturning(0, "\n404", ""),
                new HttpRequestChecker.Params("GET", "http://127.0.0.1:8080/missing", null, null));

        assertThat(result.actual()).isEqualTo("404");
    }

    @Test
    void curlFailureIsErrorNotFailed() {
        CheckResult result = checker.execute(
                ctxReturning(7, "", "Connection refused"),
                new HttpRequestChecker.Params("GET", "http://127.0.0.1:8080/", null, null));

        assertThat(result.status()).isEqualTo(CheckStatus.ERROR);
    }
}
