package com.example.devsim.api;

import com.example.devsim.runtime.application.CheckEngine;
import com.example.devsim.runtime.application.TaskRuntimeService;
import com.example.devsim.runtime.application.activity.TaskActivityService;
import com.example.devsim.task.application.TaskCatalogService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Student-facing REST API (docs §12.1). Callers are authenticated via bearer token. */
@RestController
@RequestMapping("/api")
@Profile("!cli")
public class TaskInstanceController {

    private final TaskCatalogService catalog;
    private final TaskRuntimeService runtime;
    private final CheckEngine checkEngine;
    private final TaskActivityService activity;
    private final CurrentUser currentUser;

    public TaskInstanceController(TaskCatalogService catalog, TaskRuntimeService runtime,
                                  CheckEngine checkEngine, TaskActivityService activity,
                                  CurrentUser currentUser) {
        this.catalog = catalog;
        this.runtime = runtime;
        this.checkEngine = checkEngine;
        this.activity = activity;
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
            HttpServletRequest request) {
        var view = runtime.start(currentUser.require(), body.releaseId(), idempotencyKey);
        return ApiResponse.of(view, request);
    }

    @GetMapping("/task-instances/{id}")
    public ApiResponse<TaskRuntimeService.TaskInstanceView> view(
            @PathVariable UUID id, HttpServletRequest request) {
        return ApiResponse.of(runtime.getView(id, currentUser.require()), request);
    }

    @PostMapping("/task-instances/{id}/steps/{stepId}/checks")
    public ApiResponse<CheckEngine.StepCheckOutcome> runChecks(
            @PathVariable UUID id, @PathVariable String stepId,
            @RequestBody(required = false) CheckRequest body,
            HttpServletRequest request) {
        String commandId = body != null ? body.commandId() : null;
        return ApiResponse.of(
                checkEngine.runStepChecks(id, stepId, commandId, currentUser.require()), request);
    }

    @GetMapping("/check-executions/{id}")
    public ApiResponse<CheckEngine.CheckExecutionDetail> execution(@PathVariable UUID id,
                                                                   HttpServletRequest request) {
        // 属主或观察角色（INSTRUCTOR/PLATFORM_ADMIN）可见；证据 payload 按 sensitivity 过滤
        return ApiResponse.of(
                checkEngine.getExecution(id, currentUser.require(), currentUser.role()), request);
    }

    @PostMapping("/task-instances/{id}/reset")
    public ApiResponse<TaskRuntimeService.TaskInstanceView> reset(
            @PathVariable UUID id, HttpServletRequest request) {
        return ApiResponse.of(runtime.reset(id, currentUser.require()), request);
    }

    @PostMapping("/task-instances/{id}/terminate")
    public ApiResponse<TaskRuntimeService.TaskInstanceView> terminate(
            @PathVariable UUID id, HttpServletRequest request) {
        return ApiResponse.of(runtime.terminate(id, currentUser.require()), request);
    }

    @PostMapping("/task-instances/{id}/renew")
    public ApiResponse<TaskRuntimeService.TaskInstanceView> renew(
            @PathVariable UUID id, @RequestBody(required = false) RenewRequest body,
            HttpServletRequest request) {
        return ApiResponse.of(
                runtime.renew(id, currentUser.require(), body != null ? body.minutes() : null), request);
    }

    /**
     * ADR-002 D5：UI 操作事件上报（step.selected / hint.opened，USER_REPORTED）。
     * 幂等：客户端 eventId 重复提交静默成功。
     */
    @PostMapping("/task-instances/{id}/activity")
    public ApiResponse<Map<String, Boolean>> trackActivity(
            @PathVariable UUID id, @RequestBody TrackActivityRequest body,
            HttpServletRequest request) {
        activity.trackUiEvent(id, currentUser.require(), body.eventType(),
                body.stepKey(), body.eventId(), body.payload());
        return ApiResponse.of(Map.of("recorded", true), request);
    }

    /** ADR-002 D5：操作时间线（owner 或观察角色；afterCursor 增量分页）。 */
    @GetMapping("/task-instances/{id}/activity")
    public ApiResponse<List<TaskActivityService.ActivityEventView>> activityTimeline(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "0") long afterCursor,
            @RequestParam(required = false) Integer limit,
            HttpServletRequest request) {
        return ApiResponse.of(activity.timeline(
                id, currentUser.require(), currentUser.role(), afterCursor, limit), request);
    }

    public record TrackActivityRequest(String eventType, String stepKey,
                                       Map<String, Object> payload, String eventId) {
    }

    public record StartRequest(UUID releaseId) {
    }

    public record CheckRequest(String commandId) {
    }

    public record RenewRequest(Integer minutes) {
    }
}
