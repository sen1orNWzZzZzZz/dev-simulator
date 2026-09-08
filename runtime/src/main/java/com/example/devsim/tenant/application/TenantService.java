package com.example.devsim.tenant.application;

import com.example.devsim.auth.infrastructure.AppUserEntity;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.tenant.infrastructure.MembershipEntity;
import com.example.devsim.tenant.infrastructure.MembershipRepository;
import com.example.devsim.tenant.infrastructure.MembershipRoleEntity;
import com.example.devsim.tenant.infrastructure.MembershipRoleRepository;
import com.example.devsim.tenant.infrastructure.RoleEntity;
import com.example.devsim.tenant.infrastructure.RoleRepository;
import com.example.devsim.tenant.infrastructure.TenantCapabilityEntity;
import com.example.devsim.tenant.infrastructure.TenantCapabilityRepository;
import com.example.devsim.tenant.infrastructure.TenantEntity;
import com.example.devsim.tenant.infrastructure.TenantRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 租户解析与供给（ADR-003 / 设计文档 §9.3、§11）：从已认证用户 + 请求声明的
 * 工作空间标识解析 TenantContext；注册/种子用户时供给个人租户。
 * 客户端声明的 tenantId 永不直接信任——必须存在 ACTIVE membership 且租户 ACTIVE。
 */
@Service
@Profile("!cli")
public class TenantService {

    private static final Logger log = LoggerFactory.getLogger(TenantService.class);

    public static final String TYPE_PERSONAL = "PERSONAL";
    public static final String TYPE_ENTERPRISE = "ENTERPRISE";
    public static final String TYPE_EDUCATION = "EDUCATION";

    public static final String STATUS_ACTIVE = "ACTIVE";

    /** 平台系统租户：承载公共任务定义/发布（V9 播种）。 */
    public static final String PLATFORM_CODE = "platform";

    public static final String MEMBER_INDIVIDUAL = "INDIVIDUAL";
    public static final String MEMBER_EMPLOYEE = "EMPLOYEE";
    public static final String MEMBER_STUDENT = "STUDENT";
    public static final String MEMBER_TEACHER = "TEACHER";

    private final TenantRepository tenants;
    private final MembershipRepository memberships;
    private final MembershipRoleRepository membershipRoles;
    private final RoleRepository roles;
    private final TenantCapabilityRepository capabilities;
    private final ObjectMapper objectMapper;

    public TenantService(TenantRepository tenants, MembershipRepository memberships,
                         MembershipRoleRepository membershipRoles, RoleRepository roles,
                         TenantCapabilityRepository capabilities, ObjectMapper objectMapper) {
        this.tenants = tenants;
        this.memberships = memberships;
        this.membershipRoles = membershipRoles;
        this.roles = roles;
        this.capabilities = capabilities;
        this.objectMapper = objectMapper;
    }

    /**
     * 解析请求的租户上下文（§9.3）：requestedTenantId 为空时回退到用户个人租户。
     * 无 ACTIVE membership / 租户非 ACTIVE → 403（不暴露租户是否存在以外的信息）。
     */
    public TenantContext resolveContext(AppUserEntity user, UUID requestedTenantId) {
        TenantEntity tenant;
        MembershipEntity membership;
        if (requestedTenantId == null) {
            tenant = tenants.findByTypeAndOwnerUserId(TYPE_PERSONAL, user.getId())
                    .orElseThrow(() -> ApiException.unauthorized("TENANT_PERSONAL_MISSING",
                            "Personal workspace missing for user " + user.getUsername()));
            membership = memberships.findByTenantIdAndUserId(tenant.getId(), user.getId())
                    .orElseThrow(() -> ApiException.unauthorized("TENANT_MEMBERSHIP_MISSING",
                            "Personal membership missing for user " + user.getUsername()));
        } else {
            tenant = tenants.findById(requestedTenantId)
                    .orElseThrow(() -> forbidden("TENANT_ACCESS_DENIED", "Tenant not accessible"));
            membership = memberships.findByTenantIdAndUserId(tenant.getId(), user.getId())
                    .filter(m -> STATUS_ACTIVE.equals(m.getStatus()))
                    .orElseThrow(() -> forbidden("TENANT_ACCESS_DENIED", "Tenant not accessible"));
        }
        if (!STATUS_ACTIVE.equals(tenant.getStatus())) {
            throw forbidden("TENANT_NOT_ACTIVE", "Tenant is " + tenant.getStatus());
        }
        if (!STATUS_ACTIVE.equals(membership.getStatus())) {
            throw forbidden("TENANT_ACCESS_DENIED", "Tenant not accessible");
        }

        List<MembershipRoleEntity> grants = membershipRoles.findByMembershipId(membership.getId());
        Map<UUID, RoleEntity> roleById = roles.findAllById(
                        grants.stream().map(MembershipRoleEntity::getRoleId).toList())
                .stream().collect(Collectors.toMap(RoleEntity::getId, Function.identity()));
        List<String> roleCodes = new ArrayList<>();
        Set<String> permissions = new LinkedHashSet<>();
        for (MembershipRoleEntity grant : grants) {
            RoleEntity role = roleById.get(grant.getRoleId());
            if (role == null) {
                continue;
            }
            roleCodes.add(role.getCode());
            permissions.addAll(parsePermissions(role.getPermissionsJson()));
        }
        Set<String> caps = capabilities.findByTenantId(tenant.getId()).stream()
                .map(TenantCapabilityEntity::getCapability)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return new TenantContext(user.getId(), user.getUsername(), user.getRole(),
                tenant.getId(), tenant.getCode(), tenant.getType(),
                membership.getId(), List.copyOf(roleCodes), Set.copyOf(permissions), Set.copyOf(caps));
    }

    /** 登录/注册后的工作空间列表（§11.1）：用户的全部 ACTIVE 成员关系。 */
    public List<WorkspaceView> workspacesOf(UUID userId) {
        return memberships.findByUserIdAndStatus(userId, STATUS_ACTIVE).stream()
                .map(m -> tenants.findById(m.getTenantId())
                        .map(t -> new WorkspaceView(t.getId(), t.getCode(), t.getName(), t.getType(),
                                roleCodesOf(m.getId())))
                        .orElse(null))
                .filter(w -> w != null)
                .toList();
    }

    public List<String> roleCodesOf(UUID membershipId) {
        List<MembershipRoleEntity> grants = membershipRoles.findByMembershipId(membershipId);
        if (grants.isEmpty()) {
            return List.of();
        }
        Map<UUID, RoleEntity> roleById = roles.findAllById(
                        grants.stream().map(MembershipRoleEntity::getRoleId).toList())
                .stream().collect(Collectors.toMap(RoleEntity::getId, Function.identity()));
        return grants.stream().map(g -> roleById.get(g.getRoleId()))
                .filter(r -> r != null).map(RoleEntity::getCode).toList();
    }

    /** 平台系统租户 id（公共任务的归属；不存在属环境损坏，直接 500）。 */
    public UUID platformTenantId() {
        return tenants.findByCode(PLATFORM_CODE)
                .orElseThrow(() -> new IllegalStateException("platform tenant missing (V9 seed)"))
                .getId();
    }

    /**
     * 个人空间供给（§6.1）：注册与种子用户共用。幂等——已有个人租户则跳过创建，
     * 只补缺失的角色授予（V9 回填覆盖迁移前存量用户，本方法覆盖迁移后新建用户）。
     */
    @Transactional
    public MembershipEntity provisionPersonalWorkspace(AppUserEntity user, String mappedRoleCode) {
        TenantEntity tenant = tenants.findByTypeAndOwnerUserId(TYPE_PERSONAL, user.getId())
                .orElseGet(() -> tenants.save(new TenantEntity(UUID.randomUUID(),
                        "personal-" + user.getUsername(),
                        (user.getDisplayName() != null ? user.getDisplayName() : user.getUsername())
                                + " 的个人空间",
                        TYPE_PERSONAL, user.getId())));
        UUID tenantId = tenant.getId();
        if (capabilities.findByTenantId(tenantId).isEmpty()) {
            capabilities.save(new TenantCapabilityEntity(tenantId, "PERSONAL_LAB"));
        }
        MembershipEntity membership = memberships.findByTenantIdAndUserId(tenantId, user.getId())
                .orElseGet(() -> memberships.save(new MembershipEntity(UUID.randomUUID(),
                        tenantId, user.getId(), MEMBER_INDIVIDUAL, STATUS_ACTIVE)));
        grantIfMissing(membership.getId(), "PERSONAL_OWNER", null);
        if (mappedRoleCode != null) {
            grantIfMissing(membership.getId(), mappedRoleCode, null);
        }
        return membership;
    }

    /** 授予内置角色（幂等；grantedBy 可空表示系统授予）。 */
    public void grantIfMissing(UUID membershipId, String roleCode, UUID grantedBy) {
        RoleEntity role = roles.findByTenantIdIsNullAndCode(roleCode)
                .orElseThrow(() -> new IllegalStateException("built-in role missing: " + roleCode));
        boolean exists = membershipRoles.findByMembershipId(membershipId).stream()
                .anyMatch(g -> g.getRoleId().equals(role.getId()) && "TENANT".equals(g.getScopeType()));
        if (!exists) {
            membershipRoles.save(new MembershipRoleEntity(UUID.randomUUID(), membershipId,
                    role.getId(), "TENANT", null, grantedBy));
        }
    }

    /** 旧全局角色 → 个人租户内置角色映射（§18.2 过渡桥，切换节点后删除）。 */
    public static String mapLegacyRole(String legacyRole) {
        return switch (legacyRole) {
            case "STUDENT" -> "LEARNER";
            case "INSTRUCTOR" -> "INSTRUCTOR";
            case "TASK_AUTHOR" -> "TASK_AUTHOR";
            case "TASK_REVIEWER" -> "TASK_REVIEWER";
            case "PLATFORM_ADMIN" -> "TENANT_ADMIN";
            default -> "LEARNER";
        };
    }

    private Set<String> parsePermissions(String permissionsJson) {
        try {
            return new LinkedHashSet<>(List.of(objectMapper.readValue(permissionsJson, String[].class)));
        } catch (Exception e) {
            log.warn("Unparseable role permissions_json: {}", e.getMessage());
            return Set.of();
        }
    }

    private static ApiException forbidden(String code, String message) {
        return new ApiException(code, org.springframework.http.HttpStatus.FORBIDDEN, message, null);
    }

    public record WorkspaceView(UUID tenantId, String code, String name, String type,
                                List<String> roleCodes) {
    }
}
