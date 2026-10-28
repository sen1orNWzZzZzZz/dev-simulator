package com.example.devsim.api;

import com.example.devsim.verification.application.GoalProgressService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

@RestController
@Profile("!cli")
public class GoalProgressController {
    private final GoalProgressService service;
    public GoalProgressController(GoalProgressService service) { this.service=service; }
    @GetMapping("/api/task-instances/{id}/goals")
    public ApiResponse<List<GoalProgressService.GoalView>> goals(@PathVariable UUID id,HttpServletRequest request) throws IOException { return ApiResponse.of(service.get(id),request); }
}
