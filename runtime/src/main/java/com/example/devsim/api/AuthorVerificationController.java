package com.example.devsim.api;

import com.example.devsim.verification.application.AuthorVerificationService;
import com.example.devsim.verification.domain.VerificationSpec;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

@RestController
@Profile("!cli")
@RequestMapping("/api/authoring")
public class AuthorVerificationController {
    private final AuthorVerificationService service;
    public AuthorVerificationController(AuthorVerificationService service) { this.service=service; }

    @PostMapping("/releases/{releaseId}/verifications")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR','PLATFORM_ADMIN')")
    public ResponseEntity<ApiResponse<AuthorVerificationService.JobView>> start(@PathVariable UUID releaseId,@RequestBody Command body,HttpServletRequest request) throws IOException {
        return ResponseEntity.accepted().body(ApiResponse.of(service.start(releaseId,body.commandId()),request));
    }
    @GetMapping("/releases/{releaseId}/verifications")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR','TASK_REVIEWER','PLATFORM_ADMIN')")
    public ApiResponse<List<com.example.devsim.verification.infrastructure.VerificationJobStore.Job>> list(@PathVariable UUID releaseId,HttpServletRequest request) { return ApiResponse.of(service.list(releaseId),request); }
    @GetMapping("/releases/{releaseId}/verification-plan")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR','TASK_REVIEWER','PLATFORM_ADMIN')")
    public ApiResponse<VerificationSpec> plan(@PathVariable UUID releaseId,HttpServletRequest request) throws IOException { return ApiResponse.of(service.plan(releaseId),request); }
    @GetMapping("/verifications/{jobId}")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR','TASK_REVIEWER','PLATFORM_ADMIN')")
    public ApiResponse<AuthorVerificationService.JobView> get(@PathVariable UUID jobId,HttpServletRequest request) { return ApiResponse.of(service.get(jobId),request); }
    @PostMapping("/verifications/{jobId}:cancel")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR','PLATFORM_ADMIN')")
    public ApiResponse<AuthorVerificationService.JobView> cancel(@PathVariable UUID jobId,HttpServletRequest request) { return ApiResponse.of(service.cancel(jobId),request); }
    public record Command(UUID commandId) {}
}
