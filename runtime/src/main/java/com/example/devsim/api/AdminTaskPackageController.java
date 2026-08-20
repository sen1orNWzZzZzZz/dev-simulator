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

/** Task package import (docs §12.1: requires TASK_AUTHOR). M2: review flow gates publishing. */
@RestController
@RequestMapping("/api/admin")
@Profile("!cli")
public class AdminTaskPackageController {

    private final TaskAuthoringService authoring;

    public AdminTaskPackageController(TaskAuthoringService authoring) {
        this.authoring = authoring;
    }

    @PostMapping("/task-packages/import")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR', 'PLATFORM_ADMIN')")
    public ApiResponse<TaskAuthoringService.ImportResult> importPackage(@RequestBody ImportRequest body,
                                                                        HttpServletRequest request) {
        return ApiResponse.of(authoring.importAndPublish(Path.of(body.dir())), request);
    }

    public record ImportRequest(String dir) {
    }
}
