package com.example.devsim.workspace.application;

import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.sandbox.application.SandboxCoordinator;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.application.ReleaseArtifactStore;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.example.devsim.tenant.application.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
@Profile("!cli")
public class PythonWorkspaceService {
    private final TaskInstanceRepository instances;
    private final TaskReleaseRepository releases;
    private final ReleaseArtifactStore artifacts;
    private final SandboxCoordinator sandboxes;
    private final ObjectMapper mapper;

    public PythonWorkspaceService(TaskInstanceRepository instances, TaskReleaseRepository releases,
                                  ReleaseArtifactStore artifacts, SandboxCoordinator sandboxes, ObjectMapper mapper) {
        this.instances = instances; this.releases = releases; this.artifacts = artifacts;
        this.sandboxes = sandboxes; this.mapper = mapper;
    }

    public JsonNode execute(UUID id, String user, Map<String, Object> command) {
        var tenant = TenantContext.require();
        var instance = instances.findById(id).filter(row -> tenant.tenantId().equals(row.getTenantId()) && user.equals(row.getUserId()))
                .orElseThrow(() -> ApiException.notFound("WORKSPACE_NOT_FOUND", "Workspace not found"));
        if (!Set.of("RUNNING", "COMPLETED").contains(instance.getStatus())
                || instance.getExpiresAt() != null && instance.getExpiresAt().isBefore(java.time.Instant.now())) {
            throw ApiException.conflict("WORKSPACE_NOT_READY", "Workspace is inactive or expired", Map.of());
        }
        var release = releases.findById(instance.getReleaseId()).orElseThrow();
        var root = artifacts.snapshotPathOf(release);
        if (root == null || !Files.isRegularFile(root.resolve("workspace.json"))) {
            throw ApiException.badRequest("WORKSPACE_UNSUPPORTED", "This task has no compiled Python workspace");
        }
        try {
            byte[] bytes = mapper.writeValueAsBytes(command);
            if (bytes.length > 1_200_000) throw ApiException.badRequest("WORKSPACE_REQUEST_TOO_LARGE", "Request exceeds limit");
            var executor = sandboxes.executorFor(id);
            var argv = new java.util.ArrayList<>(java.util.List.of("python3", "-I", "/opt/devsim/workspace_agent.py"));
            String encoded = Base64.getEncoder().encodeToString(bytes);
            for (int offset = 0; offset < encoded.length(); offset += 32000) argv.add(encoded.substring(offset, Math.min(offset + 32000, encoded.length())));
            var result = executor.exec(argv,
                    Duration.ofSeconds(20), 3_000_000);
            if (result.exitCode() == 124 || result.exitCode() == 137) throw new ApiException("WORKSPACE_TIMEOUT", HttpStatus.GATEWAY_TIMEOUT, "Workspace operation timed out", null);
            if (result.exitCode() != 0 || result.truncated()) throw ApiException.sandbox("Python workspace bridge failed");
            JsonNode response = mapper.readTree(result.stdout());
            if (response == null || !response.isObject()) throw ApiException.sandbox("Invalid workspace response");
            if (response.has("error")) {
                var error = response.path("error");
                String code = error.path("code").asText("WORKSPACE_ERROR");
                HttpStatus status = code.endsWith("CONFLICT") || code.endsWith("ACTIVE") ? HttpStatus.CONFLICT
                        : code.endsWith("NOT_FOUND") ? HttpStatus.NOT_FOUND
                        : code.endsWith("READ_ONLY") ? HttpStatus.FORBIDDEN
                        : code.endsWith("UNAVAILABLE") ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.BAD_REQUEST;
                throw new ApiException(code, status, error.path("message").asText(),
                        error.path("details").isObject() ? mapper.convertValue(error.path("details"), new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {}) : Map.of());
            }
            if (!response.has("data")) throw ApiException.sandbox("Workspace response missing data");
            return response.get("data");
        } catch (ApiException e) { throw e; }
        catch (IllegalStateException e) { throw ApiException.conflict("WORKSPACE_NOT_READY", "Sandbox is not ready", Map.of()); }
        catch (Exception e) { throw ApiException.sandbox("Cannot communicate with Python workspace"); }
    }
}
