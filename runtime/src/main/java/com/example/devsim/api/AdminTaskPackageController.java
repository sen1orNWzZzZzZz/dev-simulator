package com.example.devsim.api;

import com.example.devsim.runtime.application.qa.QaAuthorPreviewService;
import com.example.devsim.task.application.TaskAuthoringService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

/** Task package import (docs §12.1: requires TASK_AUTHOR). M2: import lands a DRAFT candidate; publishing goes through the review flow. */
@RestController
@RequestMapping("/api/admin")
@Profile("!cli")
public class AdminTaskPackageController {

    private final TaskAuthoringService authoring;
    private final QaAuthorPreviewService qaPreview;
    private final CurrentUser currentUser;

    public AdminTaskPackageController(TaskAuthoringService authoring, QaAuthorPreviewService qaPreview,
                                      CurrentUser currentUser) {
        this.authoring = authoring;
        this.qaPreview = qaPreview;
        this.currentUser = currentUser;
    }

    @PostMapping("/task-packages/import")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR', 'PLATFORM_ADMIN')")
    public ApiResponse<TaskAuthoringService.ImportResult> importPackage(@RequestBody ImportRequest body,
                                                                        HttpServletRequest request) {
        return ApiResponse.of(authoring.importPackage(Path.of(body.dir()), currentUser.require()), request);
    }

    /**
     * ADR-002 P4 作者预览（纯 API）：模拟失败次数下逐步返回 Agent 可见 hints +
     * 生效阶梯上限 + 判定理由链。作者/评审/平台管理员可用（release 无属主列，
     * 与评审队列同级鉴权）。
     */
    @GetMapping("/releases/{releaseId}/qa-preview")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR', 'TASK_REVIEWER', 'PLATFORM_ADMIN')")
    public ApiResponse<Map<String, Object>> qaPreview(@PathVariable UUID releaseId,
                                                      @RequestParam(required = false) String stepKey,
                                                      @RequestParam(defaultValue = "0") int attempts,
                                                      HttpServletRequest request) {
        int clamped = Math.max(0, Math.min(attempts, 999));
        return ApiResponse.of(qaPreview.preview(releaseId, stepKey, clamped), request);
    }

    public record ImportRequest(String dir) {
    }
}
