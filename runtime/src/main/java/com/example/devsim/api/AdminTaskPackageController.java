package com.example.devsim.api;

import com.example.devsim.task.application.TaskAuthoringService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Path;

/** Task package import (docs §12.1: requires TASK_AUTHOR). M2: import lands a DRAFT candidate; publishing goes through the review flow. */
@RestController
@RequestMapping("/api/admin")
@Profile("!cli")
public class AdminTaskPackageController {

    private final TaskAuthoringService authoring;
    private final CurrentUser currentUser;

    public AdminTaskPackageController(TaskAuthoringService authoring, CurrentUser currentUser) {
        this.authoring = authoring;
        this.currentUser = currentUser;
    }

    @PostMapping("/task-packages/import")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR', 'PLATFORM_ADMIN')")
    public ApiResponse<TaskAuthoringService.ImportResult> importPackage(@RequestBody ImportRequest body,
                                                                        HttpServletRequest request) {
        return ApiResponse.of(authoring.importPackage(Path.of(body.dir()), currentUser.require()), request);
    }

    public record ImportRequest(String dir) {
    }
}
