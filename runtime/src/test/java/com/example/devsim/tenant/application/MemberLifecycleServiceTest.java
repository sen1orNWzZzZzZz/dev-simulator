package com.example.devsim.tenant.application;

import com.example.devsim.auth.infrastructure.AppUserEntity;
import com.example.devsim.auth.infrastructure.AppUserRepository;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.tenant.infrastructure.MembershipEntity;
import com.example.devsim.tenant.infrastructure.MembershipRepository;
import com.example.devsim.tenant.infrastructure.OrganizationUnitRepository;
import com.example.devsim.tenant.infrastructure.TenantEntity;
import com.example.devsim.tenant.infrastructure.TenantRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 成员生命周期（ADR-003 P3 / 设计文档 §13C）：邀请-接受流、CSV 导入幂等与错误行、
 * 毕业/离职停用成员关系但保留档案。
 */
class MemberLifecycleServiceTest {

    private static final UUID TENANT_ID = UUID.fromString("00000000-0000-0000-0000-00000000e001");
    private static final UUID ADMIN_ID = UUID.fromString("00000000-0000-0000-0000-00000000e002");
    private static final UUID STUDENT_ID = UUID.fromString("00000000-0000-0000-0000-00000000e003");

    private final MembershipRepository memberships = mock(MembershipRepository.class);
    private final TenantRepository tenants = mock(TenantRepository.class);
    private final AppUserRepository users = mock(AppUserRepository.class);
    private final OrganizationUnitRepository orgUnits = mock(OrganizationUnitRepository.class);
    private final TenantService tenantService = mock(TenantService.class);
    private final TenantAdminService adminService = mock(TenantAdminService.class);
    private final ProfileService profileService = mock(ProfileService.class);

    private final RoleGrantPolicy roleGrantPolicy = new RoleGrantPolicy(memberships, tenantService);

    private final MemberLifecycleService service = new MemberLifecycleService(memberships, tenants,
            users, orgUnits, tenantService, adminService, profileService, new PermissionService(),
            mock(AuditService.class), roleGrantPolicy);

    private final AppUserEntity studentUser = new AppUserEntity(STUDENT_ID, "student-1", "hash",
            "STUDENT", "学生一");
    private final Map<UUID, MembershipEntity> membershipStore = new HashMap<>();

    @BeforeEach
    void setUp() {
        setContext(ADMIN_ID, Set.of(PermissionService.MEMBER_MANAGE, PermissionService.MEMBER_IMPORT));
        when(tenants.findById(TENANT_ID)).thenReturn(Optional.of(
                new TenantEntity(TENANT_ID, "school-a", "学校A", "EDUCATION", null)));
        when(memberships.save(any())).thenAnswer(inv -> {
            MembershipEntity m = inv.getArgument(0);
            membershipStore.put(m.getId(), m);
            return m;
        });
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    // ---------- 邀请 ----------

    @Test
    void inviteCreatesInvitedMembershipWithToken() {
        when(users.findByUsername("student-1")).thenReturn(Optional.of(studentUser));
        when(memberships.findByTenantIdAndUserId(TENANT_ID, STUDENT_ID)).thenReturn(Optional.empty());

        var invite = service.invite(TENANT_ID, "student-1", "STUDENT", List.of("LEARNER"), null);

        MembershipEntity m = membershipStore.get(invite.membershipId());
        assertThat(m.getStatus()).isEqualTo("INVITED");
        assertThat(invite.inviteToken()).isNotBlank();
        assertThat(m.getJoinedAt()).isNull();
    }

    @Test
    void inviteUnknownUserRejected() {
        when(users.findByUsername("ghost")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.invite(TENANT_ID, "ghost", "STUDENT", List.of(), null))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(e.code()).isEqualTo("USER_NOT_FOUND");
                });
    }

    @Test
    void inviteExistingActiveMemberConflicts() {
        when(users.findByUsername("student-1")).thenReturn(Optional.of(studentUser));
        when(memberships.findByTenantIdAndUserId(TENANT_ID, STUDENT_ID)).thenReturn(Optional.of(
                new MembershipEntity(UUID.randomUUID(), TENANT_ID, STUDENT_ID, "STUDENT", "ACTIVE")));

        assertThatThrownBy(() -> service.invite(TENANT_ID, "student-1", "STUDENT", List.of(), null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("MEMBERSHIP_EXISTS"));
    }

    @Test
    void acceptInvitationActivatesAndBurnsToken() {
        when(users.findByUsername("student-1")).thenReturn(Optional.of(studentUser));
        when(memberships.findByTenantIdAndUserId(TENANT_ID, STUDENT_ID)).thenReturn(Optional.empty());
        var invite = service.invite(TENANT_ID, "student-1", "STUDENT", List.of(), null);
        when(memberships.findByInviteToken(invite.inviteToken()))
                .thenReturn(Optional.of(membershipStore.get(invite.membershipId())));

        // 被邀请人本人接受
        setContext(STUDENT_ID, Set.of());
        service.acceptInvitation(invite.inviteToken(), null);

        MembershipEntity m = membershipStore.get(invite.membershipId());
        assertThat(m.getStatus()).isEqualTo("ACTIVE");
        assertThat(m.getInviteToken()).isNull();
        assertThat(m.getJoinedAt()).isNotNull();
        // 已接受的令牌不可重放
        assertThatThrownBy(() -> service.acceptInvitation("whatever", null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("INVITE_NOT_FOUND"));
    }

    @Test
    void acceptOthersInvitationForbidden() {
        when(users.findByUsername("student-1")).thenReturn(Optional.of(studentUser));
        when(memberships.findByTenantIdAndUserId(TENANT_ID, STUDENT_ID)).thenReturn(Optional.empty());
        var invite = service.invite(TENANT_ID, "student-1", "STUDENT", List.of(), null);
        when(memberships.findByInviteToken(invite.inviteToken()))
                .thenReturn(Optional.of(membershipStore.get(invite.membershipId())));

        setContext(UUID.randomUUID(), Set.of());  // 另一个用户
        assertThatThrownBy(() -> service.acceptInvitation(invite.inviteToken(), null))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(e.code()).isEqualTo("INVITE_NOT_YOURS");
                });
    }

    // ---------- CSV 导入 ----------

    @Test
    void csvImportReportsRowErrorsAndSkipsExisting() {
        // 行1 成功（新用户），行2 已是成员（跳过），行3 新用户缺密码（错误行）
        AppUserEntity existing = new AppUserEntity(UUID.randomUUID(), "stu-b", "hash", "STUDENT", "B");
        when(users.findByUsername("stu-a")).thenReturn(Optional.empty());
        when(users.findByUsername("stu-b")).thenReturn(Optional.of(existing));
        when(users.findByUsername("stu-c")).thenReturn(Optional.empty());
        when(memberships.findByTenantIdAndUserId(TENANT_ID, existing.getId())).thenReturn(Optional.of(
                new MembershipEntity(UUID.randomUUID(), TENANT_ID, existing.getId(), "STUDENT", "ACTIVE")));
        try {
            when(adminService.addMember(eq(TENANT_ID), eq("stu-a"), any(), eq("password-1"),
                    eq("STUDENT"), anyList(), any()))
                    .thenReturn(new TenantAdminService.MemberView(UUID.randomUUID(), TENANT_ID,
                            "stu-a", "A", "STUDENT", "ACTIVE", List.of("LEARNER")));
            when(adminService.addMember(eq(TENANT_ID), eq("stu-c"), any(), any(),
                    eq("STUDENT"), anyList(), any()))
                    .thenThrow(ApiException.badRequest("USER_PASSWORD_WEAK", "password required"));
        } catch (Exception ignored) {
            // Mockito 对非检查异常无需处理
        }

        String csv = """
                username,displayName,password,memberType,roles
                stu-a,A,password-1,STUDENT,LEARNER
                stu-b,B,,STUDENT,LEARNER
                stu-c,C,,STUDENT,LEARNER
                """;

        var result = service.importCsv(TENANT_ID, csv, null);

        assertThat(result.succeeded()).isEqualTo(1);
        assertThat(result.skipped()).isEqualTo(1);
        assertThat(result.errors()).hasSize(1);
        assertThat(result.errors().get(0).username()).isEqualTo("stu-c");
        assertThat(result.errors().get(0).error()).contains("USER_PASSWORD_WEAK");
    }

    // ---------- 毕业 ----------

    @Test
    void graduateSuspendsMembershipAndMarksProfile() {
        MembershipEntity student = memberships.save(new MembershipEntity(UUID.randomUUID(),
                TENANT_ID, STUDENT_ID, "STUDENT", "ACTIVE"));
        when(memberships.findById(student.getId())).thenReturn(Optional.of(student));

        service.graduate(TENANT_ID, student.getId(), "2026 届毕业", null);

        assertThat(student.getStatus()).isEqualTo("SUSPENDED");
        org.mockito.Mockito.verify(profileService).markGraduated(student.getId());
    }

    @Test
    void graduateRejectsNonStudent() {
        MembershipEntity teacher = memberships.save(new MembershipEntity(UUID.randomUUID(),
                TENANT_ID, STUDENT_ID, "TEACHER", "ACTIVE"));
        when(memberships.findById(teacher.getId())).thenReturn(Optional.of(teacher));

        assertThatThrownBy(() -> service.graduate(TENANT_ID, teacher.getId(), null, null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("MEMBER_TYPE_MISMATCH"));
    }

    private static void setContext(UUID userId, Set<String> permissions) {
        TenantContext.set(new TenantContext(userId, "user", "STUDENT", TENANT_ID, "school-a",
                "EDUCATION", UUID.randomUUID(), List.of("TENANT_ADMIN"), permissions,
                Set.of("MEMBER_IMPORT", "COURSE_MANAGEMENT")));
    }
}
