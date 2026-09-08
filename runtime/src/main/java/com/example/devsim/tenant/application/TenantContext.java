package com.example.devsim.tenant.application;

import com.example.devsim.shared.error.ApiException;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 当前请求的租户上下文（ADR-003 P2 / 设计文档 §9.3）：由 TenantResolutionFilter 在
 * 认证后解析并绑定到请求线程，请求结束必须 {@link #clear()}。
 * <p>
 * 异步路径（@Async provisioner、qa-turn 线程池、@Scheduled 清扫器）不传播本对象——
 * 租户身份从持久化行（task_instance.tenant_id 等）恢复（§18.4：上下文不能只存线程变量）。
 * platformRole 是 app_user.role 的过渡残留（§18.2），仅平台级端点使用；
 * 租户内权限一律看 permissions（来自 membership_role → role.permissions_json）。
 */
public record TenantContext(UUID userId, String username, String platformRole,
                            UUID tenantId, String tenantCode, String tenantType,
                            UUID membershipId, List<String> roleCodes,
                            Set<String> permissions, Set<String> capabilities) {

    private static final ThreadLocal<TenantContext> HOLDER = new ThreadLocal<>();

    public static void set(TenantContext ctx) {
        HOLDER.set(ctx);
    }

    public static void clear() {
        HOLDER.remove();
    }

    /** 当前请求线程的租户上下文；匿名请求与异步线程为 null。 */
    public static TenantContext current() {
        return HOLDER.get();
    }

    /** Web 请求必须存在；缺失说明 filter 未挂（服务端 bug），按 401 处理。 */
    public static TenantContext require() {
        TenantContext ctx = HOLDER.get();
        if (ctx == null) {
            throw ApiException.unauthorized("TENANT_CONTEXT_MISSING", "Tenant context not resolved");
        }
        return ctx;
    }

    public static UUID requireTenantId() {
        return require().tenantId();
    }

    /** 平台管理员（过渡桥，§18.2）：仅平台级端点与跨租户观察使用，不授予租户业务数据默认读权。 */
    public boolean isPlatformAdmin() {
        return "PLATFORM_ADMIN".equals(platformRole);
    }

    public boolean hasPermission(String permission) {
        return permissions.contains(permission);
    }

    /** 目标行是否属于当前工作空间（平台管理员跨租户管理时豁免）。 */
    public boolean owns(UUID rowTenantId) {
        return isPlatformAdmin() || tenantId.equals(rowTenantId);
    }
}
