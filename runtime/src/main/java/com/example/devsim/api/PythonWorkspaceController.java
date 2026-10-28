package com.example.devsim.api;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.workspace.application.PythonWorkspaceService;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/task-instances/{id}/workspace")
@Profile("!cli")
public class PythonWorkspaceController {
    private final PythonWorkspaceService workspace;
    private final CurrentUser user;
    public PythonWorkspaceController(PythonWorkspaceService workspace, CurrentUser user) { this.workspace = workspace; this.user = user; }

    @GetMapping("/files")
    public ApiResponse<JsonNode> files(@PathVariable UUID id, HttpServletRequest request) {
        return ApiResponse.of(workspace.execute(id, user.require(), Map.of("operation", "files")), request);
    }
    @PutMapping("/files")
    public ApiResponse<JsonNode> sync(@PathVariable UUID id, @RequestBody SyncRequest body, HttpServletRequest request) {
        if (body.files() == null) throw ApiException.badRequest("WORKSPACE_SYNC_INVALID", "files is required");
        return ApiResponse.of(workspace.execute(id, user.require(), Map.of("operation", "sync", "files", body.files())), request);
    }
    @PostMapping("/executions")
    public ApiResponse<JsonNode> run(@PathVariable UUID id, @RequestBody RunRequest body, HttpServletRequest request) {
        if (body.kind() == null || !Set.of("run", "unit", "stdout", "ast").contains(body.kind())) throw ApiException.badRequest("PYTHON_EXECUTION_INVALID", "Unknown execution kind");
        return ApiResponse.of(workspace.execute(id, user.require(), Map.of("operation", body.kind(), "path", body.path() == null ? "main.py" : body.path())), request);
    }
    @PostMapping("/debug")
    public ApiResponse<JsonNode> debug(@PathVariable UUID id, @RequestBody Map<String, Object> body, HttpServletRequest request) {
        return ApiResponse.of(workspace.execute(id, user.require(), Map.of("operation", "debug", "request", body)), request);
    }
    @PostMapping("/language")
    public ApiResponse<JsonNode> language(@PathVariable UUID id, @RequestBody Map<String, Object> body, HttpServletRequest request) {
        return ApiResponse.of(workspace.execute(id, user.require(), Map.of("operation", "language", "request", body)), request);
    }
    public record SyncRequest(java.util.List<FileChange> files) {}
    public record FileChange(String path, String content, String baseRevision) {}
    public record RunRequest(String kind, String path) {}
}
