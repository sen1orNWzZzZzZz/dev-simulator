package com.example.devsim;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class DevsimRuntimeApplicationTest {

    @TempDir
    Path taskDir;

    @Test
    void cliValidatesTaskWithoutStartingRuntimeServices() throws Exception {
        Files.writeString(taskDir.resolve("task.yaml"), """
                apiVersion: simulator.dev/v1alpha1
                kind: Task
                metadata:
                  id: cli-validation-smoke
                  version: 1.0.0
                  title: CLI validation smoke
                learning:
                  objectives: [Confirm bash exists]
                environment:
                  sandbox:
                    image: simulator/java-dev:21
                steps:
                  - id: check-bash
                    title: Check bash
                    objective: bash is available
                    instructions: Run the check.
                    completion:
                      check:
                        id: bash-exists
                        type: command.exists
                        params: { command: bash }
                completion:
                  requiredSteps: [check-bash]
                """);

        assertThat(DevsimRuntimeApplication.runCli(
                "task", "validate", taskDir.toString())).isZero();
    }

    @Test
    void cliReportsMissingTask() {
        assertThat(DevsimRuntimeApplication.runCli(
                "task", "validate", taskDir.toString())).isEqualTo(1);
    }

    @Test
    void courseCliReportsMissingManifestWithoutStartingSpring() {
        assertThat(DevsimRuntimeApplication.runCli(
                "course", "validate", taskDir.toString())).isEqualTo(1);
    }
}
