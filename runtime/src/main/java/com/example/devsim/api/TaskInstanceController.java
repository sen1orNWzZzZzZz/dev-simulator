package com.example.devsim.api;

import com.example.devsim.runtime.application.CheckEngine;
import com.example.devsim.runtime.application.TaskRuntimeService;
import com.example.devsim.task.application.TaskCatalogService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Student-facing REST API (docs §12.1, M1 subset). */
@RestController
@RequestMapping("/api")
@Profile("!cli")
public class TaskInstanceController {

    private final TaskCatalogService catalog;
    private final TaskRuntimeService runtime;
    private final CheckEngine checkEngine;
    private final CurrentUser currentUser;

    public TaskInstanceController(TaskCatalogService catalog, TaskRuntimeService runtime,
                                  CheckEngine checkEngine, CurrentUser currentUser) {
        this.catalog = catalog;
        this.runtime = runtime;
        this.checkEngine = checkEngine;
        this.currentUser = currentUser;
    }

    @GetMapping("/tasks")
    public ApiResponse<List<TaskCatalogService.CatalogEntry>> tasks(HttpServletRequest request) {
        return ApiResponse.of(catalog.publishedCatalog(), request);
    }

    @PostMapping("/task-instances")
    public ApiResponse<TaskRuntimeService.TaskInstanceView> start(
            @RequestBody StartRequest body,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "X-User-Id", required = false) String userHeader,
            HttpServletRequest request) {
        var view = runtime.start(currentUser.resolve(userHeader), body.releaseId(), idempotencyKey);
        return ApiResponse.of(view, request);
    }

    @GetMapping("/task-instances/{id}")
    public ApiResponse<TaskRuntimeService.TaskInstanceView> view(
            @PathVariable UUID id,
            @RequestHeader(value = "X-User-Id", required = false) String userHeader,
            HttpServletRequest request) {
        return ApiResponse.of(runtime.getView(id, currentUser.resolve(userHeader)), request);
    }

    @PostMapping("/task-instances/{id}/steps/{stepId}/checks")
    public ApiResponse<CheckEngine.StepCheckOutcome> runChecks(
            @PathVariable UUID id, @PathVariable String stepId,
            @RequestBody(required = false) CheckRequest body,
            @RequestHeader(value = "X-User-Id", required = false) String userHeader,
            HttpServletRequest request) {
        String commandId = body != null ? body.commandId() : null;
        return ApiResponse.of(
                checkEngine.runStepChecks(id, stepId, commandId, currentUser.resolve(userHeader)), request);
    }

    @GetMapping("/check-executions/{id}")
    public ApiResponse<CheckEngine.CheckExecutionDetail> execution(@PathVariable UUID id,
                                                                   HttpServletRequest request) {
        return ApiResponse.of(checkEngine.getExecution(id), request);
    }

    @PostMapping("/task-instances/{id}/reset")
    public ApiResponse<TaskRuntimeService.TaskInstanceView> reset(
            @PathVariable UUID id,
            @RequestHeader(value = "X-User-Id", required = false) String userHeader,
            HttpServletRequest request) {
        return ApiResponse.of(runtime.reset(id, currentUser.resolve(userHeader)), request);
    }

    @PostMapping("/task-instances/{id}/terminate")
    public ApiResponse<TaskRuntimeService.TaskInstanceView> terminate(
            @PathVariable UUID id,
            @RequestHeader(value = "X-User-Id", required = false) String userHeader,
            HttpServletRequest request) {
        return ApiResponse.of(runtime.terminate(id, currentUser.resolve(userHeader)), request);
    }

    public record StartRequest(UUID releaseId) {
    }

    public record CheckRequest(String commandId) {
    }
}
