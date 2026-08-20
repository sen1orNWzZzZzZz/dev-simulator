package com.example.devsim.api;

import com.example.devsim.runtime.application.InstanceObservationService;
import com.example.devsim.runtime.application.TaskRuntimeService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Instance-observation endpoints (docs §12.1): instructor reads, admin force-terminates. */
@RestController
@RequestMapping("/api/admin/instances")
@Profile("!cli")
public class AdminInstanceController {

    private final InstanceObservationService observation;
    private final CurrentUser currentUser;

    public AdminInstanceController(InstanceObservationService observation, CurrentUser currentUser) {
        this.observation = observation;
        this.currentUser = currentUser;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'PLATFORM_ADMIN')")
    public ApiResponse<List<InstanceObservationService.InstanceListItem>> list(HttpServletRequest request) {
        return ApiResponse.of(observation.listInstances(), request);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'PLATFORM_ADMIN')")
    public ApiResponse<InstanceObservationService.InstanceDetail> detail(@PathVariable UUID id,
                                                                         HttpServletRequest request) {
        return ApiResponse.of(observation.detail(id), request);
    }

    @PostMapping("/{id}/force-terminate")
    @PreAuthorize("hasRole('PLATFORM_ADMIN')")
    public ApiResponse<TaskRuntimeService.TaskInstanceView> forceTerminate(@PathVariable UUID id,
                                                                           HttpServletRequest request) {
        return ApiResponse.of(observation.forceTerminate(id, currentUser.require()), request);
    }
}
