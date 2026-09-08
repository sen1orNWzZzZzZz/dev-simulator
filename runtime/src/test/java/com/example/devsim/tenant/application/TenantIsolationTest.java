package com.example.devsim.tenant.application;

import com.example.devsim.auth.infrastructure.AppUserEntity;
import com.example.devsim.runtime.application.TaskRuntimeService;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.tenant.infrastructure.MembershipEntity;
import com.example.devsim.tenant.infrastructure.MembershipRepository;
import com.example.devsim.tenant.infrastructure.MembershipRoleEntity;
import com.example.devsim.tenant.infrastructure.MembershipRoleRepository;
import com.example.devsim.tenant.infrastructure.RoleEntity;
import com.example.devsim.tenant.infrastructure.RoleRepository;
import com.example.devsim.tenant.infrastructure.TenantCapabilityRepository;
import com.example.devsim.tenant.infrastructure.TenantEntity;
import com.example.devsim.tenant.infrastructure.TenantRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * ADR-003 阶段 B 退出标准（设计文档 §13「增加跨租户越权测试」、§16.1 第 12 项）：
 * 证明请求上下文永不信任客户端声明的裸 tenantId——非成员/挂起租户/挂起成员
 * 一律 403；服务层资源行的 tenant_id 必须等于当前工作空间（伪装 404，不泄露存在性）。
 */
class TenantIsolationTest {

    private static final UUID USER_ID = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID TENANT_A = UUID.fromString("00000000-0000-0000-0000-00000000aaa1");
    private static final UUID TENANT_B = UUID.fromString("00000000-0000-0000-0000-00000000bbb1");
    private static final UUID MEMBERSHIP_A = UUID.fromString("00000000-0000-0000-0000-00000000aaa2");

    private final TenantRepository tenants = mock(TenantRepository.class);
    private final MembershipRepository memberships = mock(MembershipRepository.class);
    private final MembershipRoleRepository membershipRoles = mock(MembershipRoleRepository.class);
    private final RoleRepository roles = mock(RoleRepository.class);
    private final TenantCapabilityRepository capabilities = mock(TenantCapabilityRepository.class);

    private final TenantService tenantService = new TenantService(tenants, memberships,
            membershipRoles, roles, capabilities, new ObjectMapper());
    private final PermissionService permissionService = new PermissionService();

    private final AppUserEntity user = new AppUserEntity(USER_ID, "student-1", "hash", "STUDENT", "学生一");
    private final TenantEntity tenantA = new TenantEntity(TENANT_A, "school-a", "学校A", "EDUCATION", null);
    private final MembershipEntity membershipA = new MembershipEntity(MEMBERSHIP_A, TENANT_A, USER_ID,
            TenantService.MEMBER_STUDENT, TenantService.STATUS_ACTIVE);

    @BeforeEach
    void stubActiveMembershipInTenantA() {
        when(tenants.findById(TENANT_A)).thenReturn(Optional.of(tenantA));
        when(memberships.findByTenantIdAndUserId(TENANT_A, USER_ID)).thenReturn(Optional.of(membershipA));
    }

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    // ---------- TenantService.resolveContext ----------

    @Test
    void rejectsTenantWithoutMembership() {
        TenantEntity tenantB = new TenantEntity(TENANT_B, "school-b", "学校B", "EDUCATION", null);
        when(tenants.findById(TENANT_B)).thenReturn(Optional.of(tenantB));
        when(memberships.findByTenantIdAndUserId(TENANT_B, USER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> tenantService.resolveContext(user, TENANT_B))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(e.code()).isEqualTo("TENANT_ACCESS_DENIED");
                });
    }

    @Test
    void rejectsSuspendedMembership() {
        membershipA.setStatus("SUSPENDED");

        assertThatThrownBy(() -> tenantService.resolveContext(user, TENANT_A))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(e.code()).isEqualTo("TENANT_ACCESS_DENIED");
                });
    }

    @Test
    void rejectsSuspendedTenant() {
        tenantA.setStatus("SUSPENDED");

        assertThatThrownBy(() -> tenantService.resolveContext(user, TENANT_A))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(e.code()).isEqualTo("TENANT_NOT_ACTIVE");
                });
    }

    @Test
    void fallsBackToPersonalTenantWhenNoHeader() {
        TenantEntity personal = new TenantEntity(TENANT_B, "personal-student-1", "学生一 的个人空间",
                TenantService.TYPE_PERSONAL, USER_ID);
        MembershipEntity personalMembership = new MembershipEntity(UUID.randomUUID(), TENANT_B, USER_ID,
                TenantService.MEMBER_INDIVIDUAL, TenantService.STATUS_ACTIVE);
        when(tenants.findByTypeAndOwnerUserId(TenantService.TYPE_PERSONAL, USER_ID))
                .thenReturn(Optional.of(personal));
        when(memberships.findByTenantIdAndUserId(TENANT_B, USER_ID))
                .thenReturn(Optional.of(personalMembership));

        TenantContext ctx = tenantService.resolveContext(user, null);

        assertThat(ctx.tenantId()).isEqualTo(TENANT_B);
        assertThat(ctx.tenantType()).isEqualTo(TenantService.TYPE_PERSONAL);
    }

    @Test
    void aggregatesPermissionsFromGrantedRoles() {
        RoleEntity learner = role("LEARNER", "[\"TASK_LAUNCH\"]");
        RoleEntity author = role("TASK_AUTHOR", "[\"TASK_AUTHOR\",\"TASK_REVIEW\"]");
        // mock 的 getId() 不能出现在 when() 表达式里（未完成插桩），先取出
        UUID learnerRoleId = learner.getId();
        UUID authorRoleId = author.getId();
        when(membershipRoles.findByMembershipId(MEMBERSHIP_A)).thenReturn(List.of(
                new MembershipRoleEntity(UUID.randomUUID(), MEMBERSHIP_A, learnerRoleId, "TENANT", null, null),
                new MembershipRoleEntity(UUID.randomUUID(), MEMBERSHIP_A, authorRoleId, "TENANT", null, null)));
        when(roles.findAllById(org.mockito.ArgumentMatchers.anyList()))
                .thenReturn(List.of(learner, author));

        TenantContext ctx = tenantService.resolveContext(user, TENANT_A);

        assertThat(ctx.roleCodes()).containsExactlyInAnyOrder("LEARNER", "TASK_AUTHOR");
        assertThat(ctx.permissions()).containsExactlyInAnyOrder("TASK_LAUNCH", "TASK_AUTHOR", "TASK_REVIEW");
    }

    // ---------- PermissionService ----------

    @Test
    void permissionDeniedWithoutGrant() {
        TenantContext.set(context(TENANT_A, Set.of("TASK_LAUNCH")));

        assertThatThrownBy(() -> permissionService.require(PermissionService.MEMBER_MANAGE))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(e.code()).isEqualTo("PERMISSION_DENIED");
                    assertThat(e.details()).containsEntry("permission", "MEMBER_MANAGE");
                });
    }

    @Test
    void permissionGrantedPassesAndPlatformAdminBypasses() {
        TenantContext.set(context(TENANT_A, Set.of("MEMBER_MANAGE")));
        assertThatCode(() -> permissionService.require(PermissionService.MEMBER_MANAGE))
                .doesNotThrowAnyException();

        TenantContext.set(new TenantContext(USER_ID, "admin", "PLATFORM_ADMIN", TENANT_A, "school-a",
                "EDUCATION", MEMBERSHIP_A, List.of(), Set.of(), Set.of()));
        assertThatCode(() -> permissionService.require(PermissionService.PLATFORM_TENANT_MANAGE))
                .doesNotThrowAnyException();
    }

    // ---------- 服务层资源行越权（TaskRuntimeService.assertTenantVisible） ----------

    @Test
    void crossTenantInstanceIsNotFound() {
        TaskInstanceEntity instanceOfB = new TaskInstanceEntity(UUID.randomUUID(), TENANT_B,
                "student-1", UUID.randomUUID(), "RUNNING", null);
        TenantContext.set(context(TENANT_A, Set.of()));

        assertThatThrownBy(() -> TaskRuntimeService.assertTenantVisible(instanceOfB))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    // 伪装 404：不泄露实例存在于其他租户
                    assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(e.code()).isEqualTo("TASK_STATE_NOT_FOUND");
                });
    }

    @Test
    void sameTenantAndAsyncThreadPass() {
        TaskInstanceEntity instanceOfA = new TaskInstanceEntity(UUID.randomUUID(), TENANT_A,
                "student-1", UUID.randomUUID(), "RUNNING", null);

        TenantContext.set(context(TENANT_A, Set.of()));
        assertThatCode(() -> TaskRuntimeService.assertTenantVisible(instanceOfA))
                .doesNotThrowAnyException();

        // §18.4：异步线程无 TenantContext，租户身份来自持久化行本身，不拦截
        TenantContext.clear();
        assertThatCode(() -> TaskRuntimeService.assertTenantVisible(instanceOfA))
                .doesNotThrowAnyException();
    }

    // ---------- helpers ----------

    private static RoleEntity role(String code, String permissionsJson) {
        RoleEntity role = mock(RoleEntity.class);
        UUID id = UUID.randomUUID();
        when(role.getId()).thenReturn(id);
        when(role.getCode()).thenReturn(code);
        when(role.getPermissionsJson()).thenReturn(permissionsJson);
        return role;
    }

    private static TenantContext context(UUID tenantId, Set<String> permissions) {
        return new TenantContext(USER_ID, "student-1", "STUDENT", tenantId, "school-a",
                "EDUCATION", MEMBERSHIP_A, List.of("LEARNER"), permissions, Set.of());
    }
}
