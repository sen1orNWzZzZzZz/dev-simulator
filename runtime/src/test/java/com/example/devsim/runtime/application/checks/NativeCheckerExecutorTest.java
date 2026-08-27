package com.example.devsim.runtime.application.checks;

import com.example.devsim.checker.domain.AssertionEngine;
import com.example.devsim.checker.domain.CheckStatus;
import com.example.devsim.checker.domain.CheckerRegistry;
import com.example.devsim.checker.infrastructure.CommandExistsChecker;
import com.example.devsim.sandbox.domain.SandboxExecutor;
import com.example.devsim.task.domain.AssertionSpec;
import com.example.devsim.task.domain.CheckDefinition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * NativeCheckerExecutor：承接重构前 CheckEngine.executeOne 的行为语义——
 * FAILED=学员未达成、ERROR/TIMEOUT=平台问题、assertion 未过降级为 FAILED。
 */
class NativeCheckerExecutorTest {

    private static final UUID INSTANCE = UUID.randomUUID();

    private NativeCheckerExecutor executor;
    private ValidationPlanCompiler compiler;

    /** 返回固定退出码的执行器桩。 */
    private static SandboxExecutor stubExecutor(int exitCode) {
        return (argv, timeout, maxBytes) -> new SandboxExecutor.ExecResult(
                exitCode, exitCode == 0 ? "/usr/bin/x" : "", "not found", false, Duration.ofMillis(3));
    }

    private static CheckDefinition check(String id, String type, Map<String, Object> params,
                                         AssertionSpec assertion) {
        return new CheckDefinition(id, type, null, null, null, null, params, assertion, null);
    }

    @BeforeEach
    void setUp() {
        executor = new NativeCheckerExecutor(
                new CheckerRegistry(List.of(new CommandExistsChecker())), new AssertionEngine());
        compiler = new ValidationPlanCompiler("120s");
    }

    @Test
    void exitZeroPasses() {
        var plan = compiler.compileChecks(List.of(
                check("c1", "command.exists", Map.of("command", "bash"), null)));
        var results = executor.execute(plan, stubExecutor(0), INSTANCE, "step-one");
        assertThat(results).hasSize(1);
        assertThat(results.get(0).checkId()).isEqualTo("c1");
        assertThat(results.get(0).result().status()).isEqualTo(CheckStatus.PASSED);
    }

    @Test
    void exitNonZeroFailsAsStudentFailure() {
        var plan = compiler.compileChecks(List.of(
                check("c1", "command.exists", Map.of("command", "bash"), null)));
        var results = executor.execute(plan, stubExecutor(1), INSTANCE, "step-one");
        assertThat(results.get(0).result().status()).isEqualTo(CheckStatus.FAILED);
    }

    @Test
    void hardKillExitCodeMapsToTimeoutNotStudentFailure() {
        // 容器内 timeout 命令的 124 退出码 = 平台超时（TIMEOUT），不得记为学员 FAILED
        var plan = compiler.compileChecks(List.of(
                check("c1", "command.exists", Map.of("command", "bash"), null)));
        var results = executor.execute(plan, stubExecutor(124), INSTANCE, "step-one");
        assertThat(results.get(0).result().status()).isEqualTo(CheckStatus.TIMEOUT);
    }

    @Test
    void unsafeParamsSurfaceAsError() {
        // 参数含非法字符 → IllegalArgumentException → CHECK_PARAMS_INVALID（定义侧问题，ERROR）
        var plan = compiler.compileChecks(List.of(
                check("c1", "command.exists", Map.of("command", "bash; rm -rf /"), null)));
        var results = executor.execute(plan, stubExecutor(0), INSTANCE, "step-one");
        assertThat(results.get(0).result().status()).isEqualTo(CheckStatus.ERROR);
        assertThat(results.get(0).result().summary()).contains("CHECK_PARAMS_INVALID");
    }

    @Test
    void unknownCheckerTypeSurfacesAsError() {
        var plan = compiler.compileChecks(List.of(
                check("c1", "no.such.checker", Map.of(), null)));
        var results = executor.execute(plan, stubExecutor(0), INSTANCE, "step-one");
        assertThat(results.get(0).result().status()).isEqualTo(CheckStatus.ERROR);
        assertThat(results.get(0).result().summary()).contains("CHECK_EXECUTION_ERROR");
    }

    @Test
    void failedAssertionDowngradesPassedToFailed() {
        AssertionSpec assertion = new AssertionSpec(null, "expected-marker", null, null, null, null, null);
        var plan = compiler.compileChecks(List.of(
                check("c1", "command.exists", Map.of("command", "bash"), assertion)));
        var results = executor.execute(plan, stubExecutor(0), INSTANCE, "step-one");
        // checker 本身 PASSED 但 assertion 未过 → FAILED，expected 取自 assertion
        assertThat(results.get(0).result().status()).isEqualTo(CheckStatus.FAILED);
        assertThat(results.get(0).result().expected()).isEqualTo("expected-marker");
    }
}
