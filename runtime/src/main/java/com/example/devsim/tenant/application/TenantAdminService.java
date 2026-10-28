package com.example.devsim.tenant.application;

import com.example.devsim.auth.infrastructure.AppUserEntity;
import com.example.devsim.auth.infrastructure.AppUserRepository;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.tenant.infrastructure.MembershipEntity;
import com.example.devsim.tenant.infrastructure.MembershipRepository;
import com.example.devsim.tenant.infrastructure.TenantCapabilityEntity;
import com.example.devsim.tenant.infrastructure.TenantCapabilityRepository;
import com.example.devsim.tenant.infrastructure.TenantEntity;
import com.example.devsim.tenant.infrastructure.TenantRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 租户与成员管理（ADR-003 P4 / 设计文档 §16.1-3/4/5）。
 * 平台级操作（创建租户）仅 PLATFORM_ADMIN；租户内成员操作走 PermissionService
 * 的 MEMBER_MANAGE（TENANT_OWNER/TENANT_ADMIN/MEMBER_ADMIN 持有）。
 * 所有管理操作落 audit_log（§15）。
 */
@Service
@Profile("!cli")
public class TenantAdminService {

    /** 成员状态的合法迁移目标（首期无审批流，直接迁移；§12.3 状态迁移不物理删除）。 */
    private static final Set<String> MEMBER_STATUSES = Set.of("ACTIVE", "SUSPENDED", "LEFT");

    /** 成员可授予的内置角色白名单（资源级角色授予随阶段 D 课程内核细化）。 */
    private static final Set<String> GRANTABLE_ROLES = Set.of(
            "TENANT_OWNER", "TENANT_ADMIN", "MEMBER_ADMIN", "CONTENT_ADMIN", "TENANT_AUDITOR",
            "INSTRUCTOR", "TEACHING_ASSISTANT", "LEARNER", "TASK_AUTHOR", "TASK_REVIEWER",
            "GRADER", "OBSERVER");

    private final TenantRepository tenants;
    private final MembershipRepository memberships;
    private final TenantCapabilityRepository capabilities;
    private final AppUserRepository users;
    private final TenantService tenantService;
    private final PermissionService permissions;
    private final AuditService audit;
    private final PasswordEncoder passwordEncoder;
    private final RoleGrantPolicy roleGrantPolicy;

    public TenantAdminService(TenantRepository tenants, MembershipRepository memberships,
                              TenantCapabilityRepository capabilities, AppUserRepository users,
                              TenantService tenantService, PermissionService permissions,
                              AuditService audit, PasswordEncoder passwordEncoder,
                              RoleGrantPolicy roleGrantPolicy) {
        this.tenants = tenants;
        this.memberships = memberships;
        this.capabilities = capabilities;
        this.users = users;
        this.tenantService = tenantService;
        this.permissions = permissions;
        this.audit = audit;
        this.passwordEncoder = passwordEncoder;
        this.roleGrantPolicy = roleGrantPolicy;
    }

    /** 平台管理员创建企业/学校租户（§19-3：不允许用户自助申请）。 */
    @Transactional
    public TenantView createTenant(String code, String name, String type, HttpServletRequest request) {
        permissions.require(PermissionService.PLATFORM_TENANT_MANAGE);
        TenantContext creator = TenantContext.require();
        if (!TenantService.TYPE_ENTERPRISE.equals(type) && !TenantService.TYPE_EDUCATION.equals(type)) {
            throw ApiException.badRequest("TENANT_TYPE_INVALID",
                    "type must be ENTERPRISE or EDUCATION");
        }
        if (code == null || code.isBlank() || name == null || name.isBlank()) {
            throw ApiException.badRequest("TENANT_FIELD_REQUIRED", "code and name are required");
        }
        tenants.findByCode(code).ifPresent(t -> {
            throw ApiException.conflict("TENANT_CODE_TAKEN", "Tenant code already exists", Map.of());
        });
        TenantEntity tenant = tenants.save(new TenantEntity(UUID.randomUUID(), code, name, type,
                creator.userId()));
        for (String capability : defaultCapabilities(type)) {
            capabilities.save(new TenantCapabilityEntity(tenant.getId(), capability));
        }
        // The creator must be able to enter and administer the new workspace immediately.
        // Keep tenant, capabilities, membership and owner grant in the same transaction.
        MembershipEntity owner = memberships.save(new MembershipEntity(UUID.randomUUID(),
                tenant.getId(), creator.userId(), "EXTERNAL", TenantService.STATUS_ACTIVE));
        tenantService.grantIfMissing(owner.getId(), "TENANT_OWNER", creator.userId());
        audit.record("TENANT_CREATE", "tenant", tenant.getId().toString(),
                null, code + " (" + type + ") owner=" + creator.userId(), null, request);
        return toView(tenant);
    }

    public List<TenantView> listTenants() {
        return tenants.findAll().stream().map(TenantAdminService::toView).toList();
    }

    /**
     * 管理员批量创建/纳入成员（§19-10：无账号认领流程，管理员预创建用户名和初始密码）。
     * 用户名已存在时直接加入（共享同一全局身份）；不存在时用给定初始密码创建。
     */
    @Transactional
    public MemberView addMember(UUID tenantId, String username, String displayName, String password,
                                String memberType, List<String> roleCodes, HttpServletRequest request) {
        permissions.require(PermissionService.MEMBER_MANAGE);
        requireManageable(tenantId);
        TenantEntity tenant = activeTenant(tenantId);
        if (username == null || username.isBlank()) {
            throw ApiException.badRequest("USER_FIELD_REQUIRED", "username is required");
        }
        AppUserEntity user = users.findByUsername(username).orElse(null);
        boolean created = false;
        if (user == null) {
            if (password == null || password.length() < 8) {
                throw ApiException.badRequest("USER_PASSWORD_WEAK",
                        "password (>=8 chars) is required for a new account");
            }
            user = users.save(new AppUserEntity(UUID.randomUUID(), username,
                    passwordEncoder.encode(password), "STUDENT",
                    displayName == null || displayName.isBlank() ? username : displayName));
            tenantService.provisionPersonalWorkspace(user, "LEARNER");
            created = true;
        }
        if (memberships.findByTenantIdAndUserId(tenantId, user.getId()).isPresent()) {
            throw ApiException.conflict("MEMBERSHIP_EXISTS", "User already a member of this tenant",
                    Map.of());
        }
        MembershipEntity membership = memberships.save(new MembershipEntity(UUID.randomUUID(),
                tenantId, user.getId(), memberType, TenantService.STATUS_ACTIVE));
        for (String roleCode : roleCodes == null ? List.<String>of() : roleCodes) {
            if (!GRANTABLE_ROLES.contains(roleCode)) {
                throw ApiException.badRequest("ROLE_NOT_GRANTABLE", "Cannot grant role: " + roleCode);
            }
            // Epic 0 RoleGrantPolicy：不得授予高于自身的角色；TENANT_OWNER 仅 owner/平台管理员
            roleGrantPolicy.assertGrantable(roleCode);
            tenantService.grantIfMissing(membership.getId(), roleCode, currentUserId());
        }
        audit.record(created ? "MEMBER_CREATE_AND_ADD" : "MEMBER_ADD", "membership",
                membership.getId().toString(), null,
                username + " as " + memberType + " roles=" + roleCodes, null, request);
        return toMemberView(membership, user);
    }

    /** 成员状态迁移（激活/禁用/退出）；LEFT 保留历史不物理删除（§12.3）。 */
    @Transactional
    public MemberView updateMemberStatus(UUID tenantId, UUID membershipId, String status,
                                         HttpServletRequest request) {
        permissions.require(PermissionService.MEMBER_MANAGE);
        requireManageable(tenantId);
        if (!MEMBER_STATUSES.contains(status)) {
            throw ApiException.badRequest("MEMBER_STATUS_INVALID",
                    "status must be one of " + MEMBER_STATUSES);
        }
        MembershipEntity membership = memberships.findById(membershipId)
                .filter(m -> m.getTenantId().equals(tenantId))
                .orElseThrow(() -> ApiException.notFound("MEMBERSHIP_NOT_FOUND",
                        "Membership not found: " + membershipId));
        // Epic 0 RoleGrantPolicy：不得停用最后一个 active owner
        roleGrantPolicy.assertNotLastActiveOwner(tenantId, membership, status);
        String before = membership.getStatus();
        membership.setStatus(status);
        memberships.save(membership);
        audit.record("MEMBER_STATUS_CHANGE", "membership", membershipId.toString(),
                before, status, null, request);
        AppUserEntity user = users.findById(membership.getUserId()).orElse(null);
        return toMemberView(membership, user);
    }

    public List<MemberView> listMembers(UUID tenantId) {
        permissions.require(PermissionService.MEMBER_MANAGE);
        requireManageable(tenantId);
        activeTenant(tenantId);
        return memberships.findByTenantId(tenantId).stream()
                .map(m -> toMemberView(m, users.findById(m.getUserId()).orElse(null)))
                .toList();
    }

    /** 租户能力开关（§4.2：全量替换语义；PERSONAL 租户不可改）。 */
    @Transactional
    public List<String> setCapabilities(UUID tenantId, List<String> capabilityList,
                                        HttpServletRequest request) {
        permissions.require(PermissionService.CAPABILITY_MANAGE);
        requireManageable(tenantId);
        TenantEntity tenant = activeTenant(tenantId);
        if (TenantService.TYPE_PERSONAL.equals(tenant.getType())) {
            throw ApiException.badRequest("TENANT_CAPABILITY_FIXED",
                    "Personal tenant capabilities are fixed");
        }
        List<String> before = capabilities.findByTenantId(tenantId).stream()
                .map(TenantCapabilityEntity::getCapability).sorted().toList();
        for (TenantCapabilityEntity row : capabilities.findByTenantId(tenantId)) {
            capabilities.delete(row);
        }
        for (String capability : capabilityList == null ? List.<String>of() : capabilityList) {
            capabilities.save(new TenantCapabilityEntity(tenantId, capability));
        }
        audit.record("TENANT_CAPABILITY_SET", "tenant", tenantId.toString(),
                before.toString(), String.valueOf(capabilityList), null, request);
        return capabilityList == null ? List.of() : List.copyOf(capabilityList);
    }

    public List<String> capabilitiesOf(UUID tenantId) {
        return capabilities.findByTenantId(tenantId).stream()
                .map(TenantCapabilityEntity::getCapability).toList();
    }

    private TenantEntity activeTenant(UUID tenantId) {
        TenantEntity tenant = tenants.findById(tenantId)
                .orElseThrow(() -> ApiException.notFound("TENANT_NOT_FOUND", "Tenant not found: " + tenantId));
        if (!TenantService.STATUS_ACTIVE.equals(tenant.getStatus())) {
            throw ApiException.conflict("TENANT_NOT_ACTIVE", "Tenant is " + tenant.getStatus(), Map.of());
        }
        return tenant;
    }

    /** §9.3：租户内管理操作的作用域必须等于当前工作空间（平台管理员跨租户豁免）。 */
    private void requireManageable(UUID tenantId) {
        TenantContext ctx = TenantContext.require();
        if (!ctx.isPlatformAdmin() && !ctx.tenantId().equals(tenantId)) {
            throw new ApiException("TENANT_ACCESS_DENIED", org.springframework.http.HttpStatus.FORBIDDEN,
                    "Manage operations are limited to the current workspace", null);
        }
    }

    private static UUID currentUserId() {
        TenantContext ctx = TenantContext.current();
        return ctx == null ? null : ctx.userId();
    }

    /** 租户类型只决定默认能力集（§4.1），运行期以 tenant_capability 为准。 */
    static List<String> defaultCapabilities(String type) {
        if (TenantService.TYPE_EDUCATION.equals(type)) {
            return List.of("ORGANIZATION_MANAGEMENT", "MEMBER_IMPORT", "COURSE_MANAGEMENT",
                    "ASSIGNMENT_MANAGEMENT", "REPORT_GRADING", "AUDIT_EXPORT");
        }
        return List.of("ORGANIZATION_MANAGEMENT", "MEMBER_IMPORT", "TRAINING_MANAGEMENT",
                "ASSIGNMENT_MANAGEMENT", "REPORT_GRADING", "AUDIT_EXPORT");
    }

    private static TenantView toView(TenantEntity t) {
        return new TenantView(t.getId(), t.getCode(), t.getName(), t.getType(), t.getStatus());
    }

    private MemberView toMemberView(MembershipEntity m, AppUserEntity user) {
        return new MemberView(m.getId(), m.getTenantId(),
                user == null ? null : user.getUsername(),
                user == null ? null : user.getDisplayName(),
                m.getMemberType(), m.getStatus(), tenantService.roleCodesOf(m.getId()));
    }

    public record TenantView(UUID tenantId, String code, String name, String type, String status) {
    }

    public record MemberView(UUID membershipId, UUID tenantId, String username, String displayName,
                             String memberType, String status, List<String> roleCodes) {
    }
}
