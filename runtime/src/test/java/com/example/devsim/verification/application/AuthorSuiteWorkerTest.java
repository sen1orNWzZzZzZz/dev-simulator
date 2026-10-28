package com.example.devsim.verification.application;

import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.runtime.application.checks.ValidationExecutor;
import com.example.devsim.runtime.application.checks.ValidationPlanCompiler;
import com.example.devsim.sandbox.domain.SandboxExecutor;
import com.example.devsim.task.application.TaskYamlLoader;
import com.example.devsim.verification.domain.AuthorSuite;
import com.example.devsim.verification.infrastructure.VerificationJobStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AuthorSuiteWorkerTest {
    private final VerificationJobStore store = mock(VerificationJobStore.class);
    private final ValidationExecutor executor = mock(ValidationExecutor.class);
    private final SandboxExecutor sandbox = mock(SandboxExecutor.class);
    private AuthorSuiteWorker worker;
    private final VerificationJobStore.Job job = new VerificationJobStore.Job(UUID.randomUUID(), UUID.randomUUID(),
            UUID.randomUUID(), UUID.randomUUID(), "author", UUID.randomUUID(), "digest", "suite", "image", "RUNNING",
            UUID.randomUUID(), null, null, null, null);
    private com.example.devsim.task.domain.TaskDefinition definition;
    private final AuthorSuite.Case negative = new AuthorSuite.Case("negative", "NEGATIVE", null,
            new AuthorSuite.Expect("FAILED", List.of("state")));

    @BeforeEach
    void setup() throws Exception {
        worker = new AuthorSuiteWorker(store, null, null, null, new ValidationPlanCompiler("120s"), executor,
                null, null, null, null, 1, false, 60);
        when(store.live(job)).thenReturn(true);
        definition = new TaskYamlLoader().bind(new TaskYamlLoader().readTree("""
                apiVersion: simulator.dev/v1alpha1
                kind: Task
                metadata: {id: suite-test, version: 1.0.0, title: Test}
                learning: {objectives: [State]}
                environment: {sandbox: {image: image, timeout: 10m}, network: {outbound: none}}
                steps:
                  - id: configure
                    title: Configure
                    objective: State
                    instructions: Configure
                    completion:
                      all:
                        - check: {id: state, type: command.exists, timeout: 120s, params: {command: redis-server}}
                completion: {requiredSteps: [configure]}
                """));
    }

    @AfterEach
    void close() { worker.close(); }

    private void result(CheckResult result) {
        when(executor.execute(any(), eq(sandbox), any(), eq("configure")))
                .thenReturn(List.of(new ValidationExecutor.ExecutedValidation("state", result)));
    }

    @Test
    void negativeMustFailForTheExpectedCheck() {
        result(CheckResult.failed("Missing", "exists", "missing", List.of()));
        var report = worker.evaluate(job, negative, definition, sandbox, UUID.randomUUID());
        assertThat(report.status()).isEqualTo("PASSED");
        assertThat(report.observedStatus()).isEqualTo("FAILED");
        verify(executor).execute(argThat(plan -> plan.checks().getFirst().timeout().toSeconds() == 20),
                eq(sandbox), any(), eq("configure"));
    }

    @Test
    void falsePositiveCheckerFailsTheNegativeCase() {
        result(CheckResult.passed("Exists", true));
        assertThat(worker.evaluate(job, negative, definition, sandbox, UUID.randomUUID()).status()).isEqualTo("FAILED");
    }

    @Test
    void checkerErrorCannotSatisfyANegativeCase() {
        result(CheckResult.error("Unavailable", List.of()));
        assertThat(worker.evaluate(job, negative, definition, sandbox, UUID.randomUUID()).status()).isEqualTo("ERROR");
    }

    @Test
    void checkerTimeoutCannotSatisfyANegativeCase() {
        result(CheckResult.timeout("Timed out", List.of()));
        assertThat(worker.evaluate(job, negative, definition, sandbox, UUID.randomUUID()).status()).isEqualTo("ERROR");
    }

    @Test
    void cancellationFencesExecutionAndLateResults() {
        when(store.live(job)).thenReturn(false);
        assertThatThrownBy(() -> worker.evaluate(job, negative, definition, sandbox, UUID.randomUUID()))
                .isInstanceOf(RuntimeException.class);
        verifyNoInteractions(executor);
        when(store.live(job)).thenReturn(true, false);
        result(CheckResult.passed("Exists", true));
        assertThatThrownBy(() -> worker.evaluate(job, negative, definition, sandbox, UUID.randomUUID()))
                .isInstanceOf(RuntimeException.class);
    }
}
