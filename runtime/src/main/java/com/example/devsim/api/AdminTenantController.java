package com.example.devsim.api;

import com.example.devsim.tenant.application.TenantAdminService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 平台级租户管理（ADR-003 P4 / 设计文档 §19-3）：仅 PLATFORM_ADMIN（平台角色，
 * 过渡期内仍来自 app_user.role，见 ADR-003 D6）。租户内成员管理在 TenantController。
 */
@RestController
@RequestMapping("/api/admin/tenants")
@Profile("!cli")
public class AdminTenantController {

    private final TenantAdminService adminService;

    public AdminTenantController(TenantAdminService adminService) {
        this.adminService = adminService;
    }

    @GetMapping
    @PreAuthorize("hasRole('PLATFORM_ADMIN')")
    public ApiResponse<List<TenantAdminService.TenantView>> list(HttpServletRequest request) {
        return ApiResponse.of(adminService.listTenants(), request);
    }

    @PostMapping
    @PreAuthorize("hasRole('PLATFORM_ADMIN')")
    public ApiResponse<TenantAdminService.TenantView> create(@RequestBody CreateTenantRequest body,
                                                             HttpServletRequest request) {
        return ApiResponse.of(
                adminService.createTenant(body.code(), body.name(), body.type(), request), request);
    }

    @PutMapping("/{tenantId}/capabilities")
    @PreAuthorize("hasRole('PLATFORM_ADMIN')")
    public ApiResponse<List<String>> setCapabilities(@PathVariable UUID tenantId,
                                                     @RequestBody CapabilitiesRequest body,
                                                     HttpServletRequest request) {
        return ApiResponse.of(adminService.setCapabilities(tenantId, body.capabilities(), request),
                request);
    }

    public record CreateTenantRequest(String code, String name, String type) {
    }

    public record CapabilitiesRequest(List<String> capabilities) {
    }
}
