package com.example.devsim.runtime.application.checks;

import com.example.devsim.checker.domain.AssertionEngine;
import com.example.devsim.checker.domain.CheckContext;
import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.checker.domain.CheckStatus;
import com.example.devsim.checker.domain.Checker;
import com.example.devsim.checker.domain.CheckerRegistry;
import com.example.devsim.sandbox.domain.SandboxExecutor;
import com.example.devsim.task.domain.CheckDefinition;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * ADR-001 D5 / D2：ValidationExecutor 的 P1 实现——现有 8 种基础 Checker 的
 * 进程内执行。逐字承接重构前 CheckEngine.executeOne/executeTyped/expectedOf
 * 的行为：resolve → bind params → run → assertion 求值；FAILED = 学员未达成，
 * ERROR/TIMEOUT = 平台问题，永不为学员失败。
 */
@Component
public class NativeCheckerExecutor implements ValidationExecutor {

    private static final Logger log = LoggerFactory.getLogger(NativeCheckerExecutor.class);
    private static final long DEFAULT_MAX_OUTPUT = 64 * 1024;

    private final CheckerRegistry registry;
    private final AssertionEngine assertionEngine;
    private final ObjectMapper strictMapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);

    public NativeCheckerExecutor(CheckerRegistry registry, AssertionEngine assertionEngine) {
        this.registry = registry;
        this.assertionEngine = assertionEngine;
    }

    @Override
    public List<ExecutedValidation> execute(ValidationPlan plan, SandboxExecutor sandbox,
                                            UUID instanceId, String stepKey) {
        List<ExecutedValidation> out = new ArrayList<>();
        for (ValidationPlan.PlannedCheck planned : plan.checks()) {
            out.add(new ExecutedValidation(planned.definition().id(),
                    executeOne(planned, sandbox, instanceId, stepKey)));
        }
        return out;
    }

    /** Executes one check: resolve → bind params → run → assertion. Never throws for FAIL. */
    private CheckResult executeOne(ValidationPlan.PlannedCheck planned, SandboxExecutor executor,
                                   UUID instanceId, String stepKey) {
        CheckDefinition check = planned.definition();
        Instant start = Instant.now();
        try {
            Checker<?> checker = registry.resolve(check.type(), check.effectiveCheckerVersion())
                    .orElseThrow(() -> new IllegalStateException(
                            "Checker not registered: " + check.type() + "@" + check.effectiveCheckerVersion()));
            CheckResult result = executeTyped(checker, check,
                    new CheckContext(executor, planned.timeout(), DEFAULT_MAX_OUTPUT,
                            instanceId.toString(), stepKey, check.id()));
            if (result.status() == CheckStatus.PASSED && check.assertion() != null) {
                AssertionEngine.Outcome outcome = assertionEngine.evaluate(check.assertion(), result.actual());
                if (!outcome.passed()) {
                    result = CheckResult.failed(outcome.message(), expectedOf(check), result.actual(),
                            result.diagnostics()).withEvidence(result.evidence());
                }
            }
            return result.withDuration(Duration.between(start, Instant.now()));
        } catch (IllegalArgumentException e) {
            // params binding / assertion shape problems — definition-side, surfaced as ERROR
            return CheckResult.error("CHECK_PARAMS_INVALID: " + e.getMessage(), List.of())
                    .withDuration(Duration.between(start, Instant.now()));
        } catch (Exception e) {
            log.warn("Check {} failed with exception: {}", check.id(), e.getMessage());
            return CheckResult.error("CHECK_EXECUTION_ERROR: " + e.getMessage(), List.of())
                    .withDuration(Duration.between(start, Instant.now()));
        }
    }

    @SuppressWarnings("unchecked")
    private <P> CheckResult executeTyped(Checker<?> checker, CheckDefinition check, CheckContext ctx) {
        Object params = strictMapper.convertValue(
                check.params() == null ? Map.of() : check.params(), checker.parameterType());
        return ((Checker<P>) checker).execute(ctx, (P) params);
    }

    private static Object expectedOf(CheckDefinition check) {
        var assertion = check.assertion();
        if (assertion == null) return null;
        if (assertion.equals() != null) return assertion.equals();
        if (assertion.contains() != null) return assertion.contains();
        if (assertion.matches() != null) return assertion.matches();
        if (assertion.greaterThan() != null) return assertion.greaterThan();
        if (assertion.between() != null) return assertion.between();
        if (assertion.jsonPath() != null) return assertion.jsonPath();
        if (assertion.rows() != null) return assertion.rows();
        return null;
    }
}
