package com.example.devsim.api;

import com.example.devsim.tenant.application.OrgUnitService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 组织树 API（ADR-003 P3 / 设计文档 §5.5）：读=当前工作空间成员即可；
 * 写=ORG_MANAGE。作用域固定为当前工作空间（TenantContext.requireTenantId）。
 */
@RestController
@RequestMapping("/api/tenants/current/org-units")
@Profile("!cli")
public class OrgUnitController {

    private final OrgUnitService orgUnitService;

    public OrgUnitController(OrgUnitService orgUnitService) {
        this.orgUnitService = orgUnitService;
    }

    @GetMapping
    public ApiResponse<List<OrgUnitService.OrgUnitView>> tree(HttpServletRequest request) {
        return ApiResponse.of(orgUnitService.tree(), request);
    }

    @PostMapping
    public ApiResponse<OrgUnitService.OrgUnitView> create(@RequestBody CreateOrgUnitRequest body,
                                                          HttpServletRequest request) {
        return ApiResponse.of(orgUnitService.create(body.type(), body.code(), body.name(),
                body.parentId(), body.sortOrder(), request), request);
    }

    @PatchMapping("/{unitId}")
    public ApiResponse<OrgUnitService.OrgUnitView> update(@PathVariable UUID unitId,
                                                          @RequestBody UpdateOrgUnitRequest body,
                                                          HttpServletRequest request) {
        return ApiResponse.of(orgUnitService.update(unitId, body.name(), body.sortOrder(),
                body.status(), request), request);
    }

    @PostMapping("/{unitId}:move")
    public ApiResponse<OrgUnitService.OrgUnitView> move(@PathVariable UUID unitId,
                                                        @RequestBody MoveOrgUnitRequest body,
                                                        HttpServletRequest request) {
        return ApiResponse.of(orgUnitService.move(unitId, body.parentId(), request), request);
    }

    public record CreateOrgUnitRequest(String type, String code, String name, UUID parentId,
                                       Integer sortOrder) {
    }

    public record UpdateOrgUnitRequest(String name, Integer sortOrder, String status) {
    }

    public record MoveOrgUnitRequest(UUID parentId) {
    }
}
