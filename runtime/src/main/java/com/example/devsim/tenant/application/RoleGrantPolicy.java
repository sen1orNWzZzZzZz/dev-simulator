package com.example.devsim.tenant.application;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.tenant.infrastructure.MembershipEntity;
import com.example.devsim.tenant.infrastructure.MembershipRepository;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;

/**
 * Epic 0 权限底座（实施方案 §7.7 RoleGrantPolicy）：
 * 1. 成员管理员不能授予高于自身的角色（按内置角色等级排序）；
 * 2. TENANT_OWNER 只能由当前 owner 或平台管理员授予；
 * 3. 不得停用/移出最后一个 active owner（否则租户失去任何可恢复的管理入口）。
 * 判定在应用服务层强制，与前端展示无关。
 */
@Service
@Profile("!cli")
public class RoleGrantPolicy {

    /** 内置角色等级（未知角色按 0 处理，授予仍受 GRANTABLE_ROLES 白名单限制）。 */
    static final Map<String, Integer> RANK = Map.ofEntries(
            Map.entry("TENANT_OWNER", 100),
            Map.entry("PERSONAL_OWNER", 100),
            Map.entry("TENANT_ADMIN", 90),
            Map.entry("MEMBER_ADMIN", 70),
            Map.entry("CONTENT_ADMIN", 60),
            Map.entry("TENANT_AUDITOR", 50),
            Map.entry("INSTRUCTOR", 40),
            Map.entry("TEACHING_ASSISTANT", 40),
            Map.entry("TASK_AUTHOR", 30),
            Map.entry("TASK_REVIEWER", 30),
            Map.entry("GRADER", 30),
            Map.entry("LEARNER", 10),
            Map.entry("OBSERVER", 10));

    private final MembershipRepository memberships;
    private final TenantService tenantService;

    public RoleGrantPolicy(MembershipRepository memberships, TenantService tenantService) {
        this.memberships = memberships;
        this.tenantService = tenantService;
    }

    /** 校验当前调用者可授予 roleCode；不可授则 403（可解释：带角色与调用者最高等级）。 */
    public void assertGrantable(String roleCode) {
        TenantContext ctx = TenantContext.require();
        if (ctx.isPlatformAdmin()) {
            return;
        }
        int callerRank = ctx.roleCodes().stream().mapToInt(c -> RANK.getOrDefault(c, 0)).max().orElse(0);
        int targetRank = RANK.getOrDefault(roleCode, 0);
        if ("TENANT_OWNER".equals(roleCode) && !ctx.roleCodes().contains("TENANT_OWNER")) {
            throw new ApiException("ROLE_GRANT_FORBIDDEN", HttpStatus.FORBIDDEN,
                    "TENANT_OWNER can only be granted by a current owner or platform admin",
                    Map.of("role", roleCode));
        }
        if (targetRank > callerRank) {
            throw new ApiException("ROLE_GRANT_EXCEEDS_SELF", HttpStatus.FORBIDDEN,
                    "Cannot grant role " + roleCode + " above your own highest role",
                    Map.of("role", roleCode, "callerHighestRank", callerRank));
        }
    }

    /**
     * 成员状态迁移前校验：若目标成员持有 TENANT_OWNER 且是租户最后一个 active owner，
     * 拒绝停用/移出（409 LAST_OWNER_REQUIRED）。
     */
    public void assertNotLastActiveOwner(UUID tenantId, MembershipEntity target, String newStatus) {
        if (TenantService.STATUS_ACTIVE.equals(newStatus)) {
            return;
        }
        if (!tenantService.roleCodesOf(target.getId()).contains("TENANT_OWNER")) {
            return;
        }
        boolean anotherOwner = memberships.findByTenantId(tenantId).stream()
                .filter(m -> !m.getId().equals(target.getId()))
                .filter(m -> TenantService.STATUS_ACTIVE.equals(m.getStatus()))
                .anyMatch(m -> tenantService.roleCodesOf(m.getId()).contains("TENANT_OWNER"));
        if (!anotherOwner) {
            throw ApiException.conflict("LAST_OWNER_REQUIRED",
                    "Cannot deactivate the last active TENANT_OWNER of this workspace", Map.of());
        }
    }
}
