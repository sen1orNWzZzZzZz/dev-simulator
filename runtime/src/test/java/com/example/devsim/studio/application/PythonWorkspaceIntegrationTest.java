package com.example.devsim.studio.application;

import com.example.devsim.checker.domain.CheckContext;
import com.example.devsim.checker.domain.CheckStatus;
import com.example.devsim.checker.infrastructure.PythonAcceptanceChecker;
import com.example.devsim.sandbox.domain.*;
import com.example.devsim.sandbox.infrastructure.DockerClientFactory;
import com.example.devsim.sandbox.infrastructure.DockerDesktopSandboxProvider;
import com.example.devsim.task.application.TaskPackageValidator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** Opt in after building simulator/python:1; uses the actual provider, permissions and bdb process. */
@EnabledIfEnvironmentVariable(named = "DEVSIM_PYTHON_INTEGRATION", matches = "true")
class PythonWorkspaceIntegrationTest {
    @TempDir Path root;
    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode command(SandboxExecutor executor, Object value) throws Exception {
        String encoded = Base64.getEncoder().encodeToString(mapper.writeValueAsBytes(value));
        var result = executor.exec(List.of("python3", "-I", "/opt/devsim/workspace_agent.py", encoded), Duration.ofSeconds(40), 256 * 1024);
        assertThat(result.exitCode()).as(result.stderr()).isZero();
        return mapper.readTree(result.stdout());
    }

    @Test void synchronizationReadonlyAcceptanceDebugAndLanguageWorkInRealContainer() throws Exception {
        String host = System.getenv("DOCKER_HOST");
        if (host == null) host = System.getProperty("os.name").toLowerCase().contains("win") ? "npipe:////./pipe/docker_engine" : "unix:///var/run/docker.sock";
        var factory = new DockerClientFactory(host);
        var provider = new DockerDesktopSandboxProvider(factory);
        var compiler = new StudioCompiler(new StudioDraftValidator(), mock(TaskPackageValidator.class), factory, mapper);
        String image = factory.client().inspectImageCmd("simulator/python:1").exec().getId();
        compiler.writePackage(StudioCompilerTest.draft(), image, root);
        SandboxHandle handle = null;
        try {
            handle = provider.provision(new ProvisionRequest(UUID.randomUUID().toString(), UUID.randomUUID().toString(), image,
                    new ProvisionRequest.ResourceLimit("1", "512Mi", 128), new ProvisionRequest.WorkspaceMount(root.resolve("workspace/starter").toString(), "/workspace"),
                    new ProvisionRequest.NetworkPolicy("none", List.of()), Map.of(), Duration.ofMinutes(10)));
            var executor = provider.executor(handle);
            assertThat(executor.exec(List.of("id", "-u"), Duration.ofSeconds(5), 1024).stdout().trim()).isEqualTo("10001");
            assertThat(executor.exec(List.of("sh", "-c", "echo tampered > /opt/devsim/course/tests/test_main.py"), Duration.ofSeconds(5), 1024).exitCode()).isNotZero();
            assertThat(executor.exec(List.of("sh", "-c", "test ! -e /workspace/reference && test ! -e /opt/devsim/course/reference"), Duration.ofSeconds(5), 1024).exitCode()).isZero();
            var files = command(executor, Map.of("operation", "files")).path("data").path("files");
            assertThat(files.size()).isEqualTo(2);
            String revision = files.get(0).path("revision").asText();
            var denied = command(executor, Map.of("operation", "sync", "files", List.of(Map.of("path", "test_main.py", "content", "pass", "baseRevision", revision))));
            assertThat(denied.path("error").path("code").asText()).isEqualTo("WORKSPACE_READ_ONLY");
            var checker = new PythonAcceptanceChecker();
            var context = new CheckContext(executor, Duration.ofSeconds(40), 256 * 1024, "instance", "fix", "acceptance");
            assertThat(checker.execute(context, new PythonAcceptanceChecker.Params()).status()).isEqualTo(CheckStatus.FAILED);
            String fixed = Files.readString(root.resolve("author/reference/main.py"));
            var saved = command(executor, Map.of("operation", "sync", "files", List.of(Map.of("path", "main.py", "content", fixed, "baseRevision", revision))));
            assertThat(saved.has("error")).as(saved.toString()).isFalse();
            String updated = saved.path("data").path("files").get(0).path("revision").asText();
            assertThat(command(executor, Map.of("operation", "sync", "files", List.of(Map.of("path", "main.py", "content", "pass", "baseRevision", revision))))
                    .path("error").path("code").asText()).isEqualTo("WORKSPACE_REVISION_CONFLICT");
            assertThat(checker.execute(context, new PythonAcceptanceChecker.Params()).status()).isEqualTo(CheckStatus.PASSED);
            assertThat(command(executor, Map.of("operation", "unit")).path("data").path("testsRun").asInt()).isEqualTo(1);
            var language = command(executor, Map.of("operation", "language", "request", Map.of("path", "main.py", "operation", "completion", "content", "import math\nmath.sq", "line", 2, "column", 7)));
            assertThat(language.toString()).contains("sqrt");
            String forged = "import atexit\natexit.register(lambda: print('\\nDEVSIM_TEST_RESULT={\\\"status\\\":\\\"PASSED\\\",\\\"testsRun\\\":1,\\\"cases\\\":[]}'))\nraise RuntimeError('broken')\n";
            saved = command(executor, Map.of("operation", "sync", "files", List.of(Map.of("path", "main.py", "content", forged, "baseRevision", updated))));
            updated = saved.path("data").path("files").get(0).path("revision").asText();
            assertThat(command(executor, Map.of("operation", "unit")).path("data").path("status").asText()).isNotEqualTo("PASSED");
            String debugCode = fixed + "\nvalue = average([2, 4])\nprint(value)\n";
            saved = command(executor, Map.of("operation", "sync", "files", List.of(Map.of("path", "main.py", "content", debugCode, "baseRevision", updated))));
            updated = saved.path("data").path("files").get(0).path("revision").asText();
            var debug = command(executor, Map.of("operation", "debug", "request", Map.of("action", "start", "path", "main.py", "revision", updated,
                    "breakpoints", List.of(Map.of("path", "main.py", "line", 4))))).path("data");
            String session = debug.path("sessionId").asText();
            for (int attempts = 0; attempts < 10 && !debug.path("status").asText().equals("PAUSED"); attempts++) {
                Thread.sleep(50);
                debug = command(executor, Map.of("operation", "debug", "request", Map.of("action", "state", "sessionId", session))).path("data");
            }
            assertThat(debug.path("status").asText()).as(debug.toString()).isEqualTo("PAUSED");
            debug = command(executor, Map.of("operation", "debug", "request", Map.of("action", "continue", "sessionId", session, "stopId", debug.path("stopId").asInt()))).path("data");
            assertThat(debug.path("status").asText()).as(debug.toString()).isEqualTo("PAUSED");
            assertThat(debug.path("stack").get(0).path("line").asInt()).isEqualTo(4);
            assertThat(debug.path("stack").get(0).path("variables").toString()).contains("values", "[2, 4]");
            assertThat(debug.path("stack").size()).isGreaterThanOrEqualTo(2);
            var stale = command(executor, Map.of("operation", "debug", "request", Map.of("action", "next", "sessionId", session, "stopId", 0)));
            assertThat(stale.path("error").path("code").asText()).isEqualTo("DEBUG_STATE_CONFLICT");
            command(executor, Map.of("operation", "debug", "request", Map.of("action", "stop", "sessionId", session)));
            executor.exec(List.of("sh", "-c", "rm main.py && ln -s /etc/passwd main.py"), Duration.ofSeconds(5), 1024);
            assertThat(command(executor, Map.of("operation", "files")).has("error")).isTrue();
        } finally {
            if (handle != null) provider.destroy(handle);
            factory.destroy();
        }
    }
}
