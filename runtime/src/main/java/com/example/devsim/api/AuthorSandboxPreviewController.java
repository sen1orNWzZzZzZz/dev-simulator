package com.example.devsim.api;

import com.example.devsim.runtime.application.TaskRuntimeService;
import com.example.devsim.task.application.AuthorSandboxPreviewService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@Profile("!cli")
@RequestMapping("/api/authoring/releases")
public class AuthorSandboxPreviewController {
    private final AuthorSandboxPreviewService previews;
    public AuthorSandboxPreviewController(AuthorSandboxPreviewService previews) { this.previews=previews; }

    @PostMapping("/{releaseId}/preview")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR','PLATFORM_ADMIN')")
    public ApiResponse<TaskRuntimeService.TaskInstanceView> start(@PathVariable UUID releaseId,@RequestBody PreviewRequest body,HttpServletRequest request) {
        return ApiResponse.of(previews.start(releaseId,body.commandId()),request);
    }
    public record PreviewRequest(UUID commandId) {}
}
