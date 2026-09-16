package com.example.devsim.tenant.application;

import com.example.devsim.shared.error.ApiException;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * 权限服务（ADR-003 P3 / 设计文档 §8.4）：业务授权的单一入口。
 * 权限来自 TenantContext（membership_role → role.permissions_json），
 * 不再由全局 app_user.role 直接决定（旧 @PreAuthorize 角色门在切换节点前保留，
 * 见 ADR-003 D6；新代码一律走本服务）。
 */
@Service
@Profile("!cli")
public class PermissionService {

    /** 权限枚举（V9 内置角色 permissions_json 的取值域）。 */
    public static final String TASK_LAUNCH = "TASK_LAUNCH";
    public static final String TASK_AUTHOR = "TASK_AUTHOR";
    public static final String TASK_REVIEW = "TASK_REVIEW";
    public static final String INSTANCE_OBSERVE = "INSTANCE_OBSERVE";
    public static final String GRADE = "GRADE";
    public static final String MEMBER_MANAGE = "MEMBER_MANAGE";
    public static final String MEMBER_IMPORT = "MEMBER_IMPORT";
    public static final String ORG_MANAGE = "ORG_MANAGE";
    public static final String PROFILE_VIEW = "PROFILE_VIEW";
    public static final String PROFILE_MANAGE = "PROFILE_MANAGE";
    public static final String COURSE_MANAGE = "COURSE_MANAGE";
    public static final String TENANT_MANAGE = "TENANT_MANAGE";
    public static final String CAPABILITY_MANAGE = "CAPABILITY_MANAGE";
    public static final String AUDIT_VIEW = "AUDIT_VIEW";
    public static final String AUDIT_EXPORT = "AUDIT_EXPORT";
    public static final String PLATFORM_TENANT_MANAGE = "PLATFORM_TENANT_MANAGE";
    public static final String PLATFORM_USER_MANAGE = "PLATFORM_USER_MANAGE";
    public static final String SUPPORT_ACCESS = "SUPPORT_ACCESS";

    /** 当前上下文拥有权限则放行，否则 403（可解释：错误详情带缺失权限与当前租户）。 */
    public void require(String permission) {
        TenantContext ctx = TenantContext.require();
        if (!ctx.hasPermission(permission) && !ctx.isPlatformAdmin()) {
            throw new ApiException("PERMISSION_DENIED", HttpStatus.FORBIDDEN,
                    "Missing permission " + permission + " in workspace " + ctx.tenantCode(),
                    Map.of("permission", permission, "tenantId", ctx.tenantId().toString()));
        }
    }

    public boolean has(String permission) {
        TenantContext ctx = TenantContext.current();
        return ctx != null && (ctx.hasPermission(permission) || ctx.isPlatformAdmin());
    }

    /**
     * Epic 0 权限底座：租户能力（tenant_capability）在应用服务层强制——不能只用于前端
     * 展示/隐藏入口。任一能力命中即放行；平台管理员跨租户管理豁免。
     */
    public void requireAnyCapability(String... capabilities) {
        TenantContext ctx = TenantContext.require();
        if (ctx.isPlatformAdmin()) {
            return;
        }
        for (String capability : capabilities) {
            if (ctx.capabilities().contains(capability)) {
                return;
            }
        }
        throw new ApiException("CAPABILITY_NOT_GRANTED", HttpStatus.FORBIDDEN,
                "Workspace " + ctx.tenantCode() + " lacks capability "
                        + String.join("/", capabilities),
                Map.of("capabilities", String.join(",", capabilities),
                        "tenantId", ctx.tenantId().toString()));
    }
}
