package com.example.devsim.tenant.application;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.tenant.infrastructure.MembershipEntity;
import com.example.devsim.tenant.infrastructure.MembershipRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Epic 0 权限底座：RoleGrantPolicy
 * - 授予高于自身最高等级的角色 → 403 ROLE_GRANT_EXCEEDS_SELF
 * - TENANT_OWNER 仅当前 owner / 平台管理员可授 → 403 ROLE_GRANT_FORBIDDEN
 * - 停用最后一个 active owner → 409 LAST_OWNER_REQUIRED
 */
class RoleGrantPolicyTest {

    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private MembershipRepository memberships;
    private TenantService tenantService;
    private RoleGrantPolicy policy;

    @BeforeEach
    void setUp() {
        memberships = mock(MembershipRepository.class);
        tenantService = mock(TenantService.class);
        policy = new RoleGrantPolicy(memberships, tenantService);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private void asCaller(String platformRole, String... roleCodes) {
        TenantContext.set(new TenantContext(UUID.randomUUID(), "caller", platformRole, TENANT, "school-a",
                "EDUCATION", UUID.randomUUID(), List.of(roleCodes), Set.of(), Set.of()));
    }

    // ---------- 授予等级约束 ----------

    @Test
    void memberAdminCannotGrantAboveSelf() {
        asCaller(null, "MEMBER_ADMIN");
        assertThatThrownBy(() -> policy.assertGrantable("TENANT_ADMIN"))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.code()).isEqualTo("ROLE_GRANT_EXCEEDS_SELF");
                    assertThat(e.status().value()).isEqualTo(403);
                });
    }

    @Test
    void memberAdminCanGrantEqualOrLowerRoles() {
        asCaller(null, "MEMBER_ADMIN");
        assertThatCode(() -> policy.assertGrantable("MEMBER_ADMIN")).doesNotThrowAnyException();
        assertThatCode(() -> policy.assertGrantable("INSTRUCTOR")).doesNotThrowAnyException();
        assertThatCode(() -> policy.assertGrantable("LEARNER")).doesNotThrowAnyException();
    }

    @Test
    void tenantOwnerGrantRestrictedToOwners() {
        asCaller(null, "TENANT_ADMIN");
        assertThatThrownBy(() -> policy.assertGrantable("TENANT_OWNER"))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("ROLE_GRANT_FORBIDDEN"));
    }

    @Test
    void tenantOwnerCanGrantOwner() {
        asCaller(null, "TENANT_OWNER");
        assertThatCode(() -> policy.assertGrantable("TENANT_OWNER")).doesNotThrowAnyException();
    }

    @Test
    void platformAdminBypassesAllGrantChecks() {
        asCaller("PLATFORM_ADMIN");
        assertThatCode(() -> policy.assertGrantable("TENANT_OWNER")).doesNotThrowAnyException();
    }

    // ---------- 最后 owner 保护 ----------

    @Test
    void deactivatingLastActiveOwnerRejected() {
        MembershipEntity owner = new MembershipEntity(UUID.randomUUID(), TENANT, UUID.randomUUID(),
                "EMPLOYEE", "ACTIVE");
        when(tenantService.roleCodesOf(owner.getId())).thenReturn(List.of("TENANT_OWNER"));
        when(memberships.findByTenantId(TENANT)).thenReturn(List.of(owner));

        assertThatThrownBy(() -> policy.assertNotLastActiveOwner(TENANT, owner, "SUSPENDED"))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.code()).isEqualTo("LAST_OWNER_REQUIRED");
                    assertThat(e.status().value()).isEqualTo(409);
                });
    }

    @Test
    void deactivatingOwnerAllowedWhenAnotherActiveOwnerExists() {
        MembershipEntity owner = new MembershipEntity(UUID.randomUUID(), TENANT, UUID.randomUUID(),
                "EMPLOYEE", "ACTIVE");
        MembershipEntity other = new MembershipEntity(UUID.randomUUID(), TENANT, UUID.randomUUID(),
                "EMPLOYEE", "ACTIVE");
        when(tenantService.roleCodesOf(owner.getId())).thenReturn(List.of("TENANT_OWNER"));
        when(tenantService.roleCodesOf(other.getId())).thenReturn(List.of("TENANT_OWNER"));
        when(memberships.findByTenantId(TENANT)).thenReturn(List.of(owner, other));

        assertThatCode(() -> policy.assertNotLastActiveOwner(TENANT, owner, "SUSPENDED"))
                .doesNotThrowAnyException();
    }

    @Test
    void deactivatingNonOwnerUnrestricted() {
        MembershipEntity member = new MembershipEntity(UUID.randomUUID(), TENANT, UUID.randomUUID(),
                "STUDENT", "ACTIVE");
        when(tenantService.roleCodesOf(member.getId())).thenReturn(List.of("LEARNER"));

        assertThatCode(() -> policy.assertNotLastActiveOwner(TENANT, member, "SUSPENDED"))
                .doesNotThrowAnyException();
    }

    @Test
    void activatingOwnerUnrestricted() {
        MembershipEntity owner = new MembershipEntity(UUID.randomUUID(), TENANT, UUID.randomUUID(),
                "EMPLOYEE", "SUSPENDED");
        // 激活操作不触发 owner 保护（即便 roleCodesOf 返回 OWNER 也应直接放行）
        assertThatCode(() -> policy.assertNotLastActiveOwner(TENANT, owner, "ACTIVE"))
                .doesNotThrowAnyException();
    }
}
