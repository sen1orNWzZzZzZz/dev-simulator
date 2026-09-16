package com.example.devsim.tenant.application;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.tenant.infrastructure.OrganizationUnitEntity;
import com.example.devsim.tenant.infrastructure.OrganizationUnitRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 通用组织树（ADR-003 P3 / 设计文档 §5.5、§16.1-6）：企业/学校复用，type 自由取值
 * （COMPANY/DEPARTMENT/…/COLLEGE/ADMINISTRATIVE_CLASS）。path 为物化路径（/ 分隔 code），
 * 移动节点时同步重算全部子孙；组织树只用于归属/筛选/统计，不承载授权（§5.5 末尾）。
 */
@Service
@Profile("!cli")
public class OrgUnitService {

    private final OrganizationUnitRepository orgUnits;
    private final PermissionService permissions;
    private final AuditService audit;

    public OrgUnitService(OrganizationUnitRepository orgUnits, PermissionService permissions,
                          AuditService audit) {
        this.orgUnits = orgUnits;
        this.permissions = permissions;
        this.audit = audit;
    }

    /** 当前工作空间的组织树（平铺按 path 排序，前端按 parentId 组装）。成员即可读——树用于筛选。 */
    public List<OrgUnitView> tree() {
        UUID tenantId = TenantContext.requireTenantId();
        return orgUnits.findByTenantIdOrderByPath(tenantId).stream().map(OrgUnitService::toView).toList();
    }

    @Transactional
    public OrgUnitView create(String type, String code, String name, UUID parentId, Integer sortOrder,
                              HttpServletRequest request) {
        permissions.require(PermissionService.ORG_MANAGE);
        // Epic 0：能力开关在应用服务强制（未授予 ORGANIZATION_MANAGEMENT 的租户不可变更组织树）
        permissions.requireAnyCapability("ORGANIZATION_MANAGEMENT");
        UUID tenantId = TenantContext.requireTenantId();
        if (type == null || type.isBlank() || code == null || code.isBlank()
                || name == null || name.isBlank()) {
            throw ApiException.badRequest("ORG_FIELD_REQUIRED", "type, code and name are required");
        }
        String path;
        if (parentId == null) {
            path = code;
        } else {
            OrganizationUnitEntity parent = orgUnits.findById(parentId)
                    .filter(p -> p.getTenantId().equals(tenantId))
                    .orElseThrow(() -> ApiException.badRequest("ORG_PARENT_INVALID",
                            "parent unit not found in current workspace"));
            if (!"ACTIVE".equals(parent.getStatus())) {
                throw ApiException.badRequest("ORG_PARENT_INACTIVE", "parent unit is INACTIVE");
            }
            path = parent.getPath() + "/" + code;
        }
        OrganizationUnitEntity unit = orgUnits.save(new OrganizationUnitEntity(UUID.randomUUID(),
                tenantId, parentId, type, code, name, path, sortOrder == null ? 0 : sortOrder));
        audit.record("ORG_UNIT_CREATE", "org_unit", unit.getId().toString(),
                null, path + " (" + type + ")", null, request);
        return toView(unit);
    }

    @Transactional
    public OrgUnitView update(UUID unitId, String name, Integer sortOrder, String status,
                              HttpServletRequest request) {
        permissions.require(PermissionService.ORG_MANAGE);
        // Epic 0：能力开关在应用服务强制（未授予 ORGANIZATION_MANAGEMENT 的租户不可变更组织树）
        permissions.requireAnyCapability("ORGANIZATION_MANAGEMENT");
        OrganizationUnitEntity unit = loadOwn(unitId);
        String before = unit.getName() + "|" + unit.getSortOrder() + "|" + unit.getStatus();
        if (name != null && !name.isBlank()) {
            unit.rename(name);
        }
        if (sortOrder != null) {
            unit.setSortOrder(sortOrder);
        }
        if (status != null) {
            if (!"ACTIVE".equals(status) && !"INACTIVE".equals(status)) {
                throw ApiException.badRequest("ORG_STATUS_INVALID", "status must be ACTIVE or INACTIVE");
            }
            unit.setStatus(status);
        }
        orgUnits.save(unit);
        audit.record("ORG_UNIT_UPDATE", "org_unit", unitId.toString(),
                before, unit.getName() + "|" + unit.getSortOrder() + "|" + unit.getStatus(),
                null, request);
        return toView(unit);
    }

    /**
     * 移动子树：重挂 parent 并重算本节点与全部子孙的 path。
     * 环检测：新父节点不能是本节点或其后代（path 前缀判定）。
     */
    @Transactional
    public OrgUnitView move(UUID unitId, UUID newParentId, HttpServletRequest request) {
        permissions.require(PermissionService.ORG_MANAGE);
        // Epic 0：能力开关在应用服务强制（未授予 ORGANIZATION_MANAGEMENT 的租户不可变更组织树）
        permissions.requireAnyCapability("ORGANIZATION_MANAGEMENT");
        OrganizationUnitEntity unit = loadOwn(unitId);
        UUID tenantId = unit.getTenantId();
        String newPath;
        if (newParentId == null) {
            newPath = unit.getCode();
        } else {
            OrganizationUnitEntity parent = orgUnits.findById(newParentId)
                    .filter(p -> p.getTenantId().equals(tenantId))
                    .orElseThrow(() -> ApiException.badRequest("ORG_PARENT_INVALID",
                            "parent unit not found in current workspace"));
            if (parent.getId().equals(unitId) || parent.getPath().startsWith(unit.getPath() + "/")
                    || parent.getPath().equals(unit.getPath())) {
                throw ApiException.badRequest("ORG_MOVE_CYCLE", "cannot move a unit under its own subtree");
            }
            newPath = parent.getPath() + "/" + unit.getCode();
        }
        String oldPath = unit.getPath();
        List<OrganizationUnitEntity> descendants = orgUnits.findByTenantIdOrderByPath(tenantId).stream()
                .filter(u -> u.getPath().startsWith(oldPath + "/"))
                .sorted(Comparator.comparing(OrganizationUnitEntity::getPath))
                .toList();
        unit.moveTo(newParentId, newPath);
        orgUnits.save(unit);
        for (OrganizationUnitEntity descendant : descendants) {
            descendant.moveTo(descendant.getParentId(),
                    newPath + descendant.getPath().substring(oldPath.length()));
            orgUnits.save(descendant);
        }
        audit.record("ORG_UNIT_MOVE", "org_unit", unitId.toString(),
                oldPath, newPath, null, request);
        return toView(unit);
    }

    private OrganizationUnitEntity loadOwn(UUID unitId) {
        return orgUnits.findById(unitId)
                .filter(u -> u.getTenantId().equals(TenantContext.requireTenantId()))
                .orElseThrow(() -> ApiException.notFound("ORG_UNIT_NOT_FOUND", "Org unit not found: " + unitId));
    }

    static OrgUnitView toView(OrganizationUnitEntity u) {
        return new OrgUnitView(u.getId(), u.getParentId(), u.getType(), u.getCode(), u.getName(),
                u.getPath(), u.getSortOrder(), u.getStatus());
    }

    public record OrgUnitView(UUID id, UUID parentId, String type, String code, String name,
                              String path, int sortOrder, String status) {
    }
}
