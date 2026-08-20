package com.example.devsim.api;

import com.example.devsim.task.application.TaskReviewService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Review-workflow endpoints (docs §9.1/§12.1): role-gated per method. */
@RestController
@RequestMapping("/api/admin")
@Profile("!cli")
public class AdminReviewController {

    private final TaskReviewService reviewService;
    private final CurrentUser currentUser;

    public AdminReviewController(TaskReviewService reviewService, CurrentUser currentUser) {
        this.reviewService = reviewService;
        this.currentUser = currentUser;
    }

    @GetMapping("/definitions")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR', 'TASK_REVIEWER', 'PLATFORM_ADMIN')")
    public ApiResponse<List<TaskReviewService.DefinitionView> > definitions(HttpServletRequest request) {
        return ApiResponse.of(reviewService.listDefinitions(), request);
    }

    @GetMapping("/definitions/{taskKey}/releases")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR', 'TASK_REVIEWER', 'PLATFORM_ADMIN')")
    public ApiResponse<List<TaskReviewService.ReleaseView>> releases(@PathVariable String taskKey,
                                                                     HttpServletRequest request) {
        return ApiResponse.of(reviewService.listReleases(taskKey), request);
    }

    @GetMapping("/releases/{id}/review-detail")
    @PreAuthorize("hasAnyRole('TASK_REVIEWER', 'PLATFORM_ADMIN')")
    public ApiResponse<TaskReviewService.ReviewDetail> reviewDetail(@PathVariable UUID id,
                                                                    HttpServletRequest request) {
        return ApiResponse.of(reviewService.reviewDetail(id), request);
    }

    @PostMapping("/releases/{id}/submit")
    @PreAuthorize("hasRole('TASK_AUTHOR')")
    public ApiResponse<TaskReviewService.ReleaseView> submit(@PathVariable UUID id,
                                                             HttpServletRequest request) {
        return ApiResponse.of(reviewService.submit(id, currentUser.require()), request);
    }

    @PostMapping("/releases/{id}/approve")
    @PreAuthorize("hasAnyRole('TASK_REVIEWER', 'PLATFORM_ADMIN')")
    public ApiResponse<TaskReviewService.ReleaseView> approve(@PathVariable UUID id,
                                                              HttpServletRequest request) {
        return ApiResponse.of(reviewService.approve(id, currentUser.require()), request);
    }

    @PostMapping("/releases/{id}/reject")
    @PreAuthorize("hasAnyRole('TASK_REVIEWER', 'PLATFORM_ADMIN')")
    public ApiResponse<TaskReviewService.ReleaseView> reject(@PathVariable UUID id,
                                                             @RequestBody RejectRequest body,
                                                             HttpServletRequest request) {
        return ApiResponse.of(reviewService.reject(id, currentUser.require(), body.reason()), request);
    }

    @PostMapping("/definitions/{taskKey}/deprecate")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR', 'TASK_REVIEWER', 'PLATFORM_ADMIN')")
    public ApiResponse<Void> deprecate(@PathVariable String taskKey, HttpServletRequest request) {
        reviewService.deprecate(taskKey, currentUser.require());
        return ApiResponse.of(null, request);
    }

    @PostMapping("/definitions/{taskKey}/archive")
    @PreAuthorize("hasRole('PLATFORM_ADMIN')")
    public ApiResponse<Void> archive(@PathVariable String taskKey, HttpServletRequest request) {
        reviewService.archive(taskKey, currentUser.require());
        return ApiResponse.of(null, request);
    }

    public record RejectRequest(String reason) {
    }
}
