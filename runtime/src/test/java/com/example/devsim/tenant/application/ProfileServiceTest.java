package com.example.devsim.tenant.application;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.tenant.infrastructure.EmployeeProfileRepository;
import com.example.devsim.tenant.infrastructure.MembershipEntity;
import com.example.devsim.tenant.infrastructure.MembershipRepository;
import com.example.devsim.tenant.infrastructure.OrgMembershipHistoryEntity;
import com.example.devsim.tenant.infrastructure.OrgMembershipHistoryRepository;
import com.example.devsim.tenant.infrastructure.OrganizationUnitEntity;
import com.example.devsim.tenant.infrastructure.OrganizationUnitRepository;
import com.example.devsim.tenant.infrastructure.StudentProfileEntity;
import com.example.devsim.tenant.infrastructure.StudentProfileRepository;
import com.example.devsim.tenant.infrastructure.TeacherProfileRepository;
import com.example.devsim.tenant.infrastructure.TenantEntity;
import com.example.devsim.tenant.infrastructure.TenantRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 档案服务（ADR-003 P3 / 设计文档 §6）：类型匹配约束、学号唯一、
 * 转班/转部门写历史（关旧窗开新窗，不改写）。
 */
class ProfileServiceTest {

    private static final UUID TENANT_SCHOOL = UUID.fromString("00000000-0000-0000-0000-00000000d001");
    private static final UUID TENANT_CORP = UUID.fromString("00000000-0000-0000-0000-00000000d002");
    private static final UUID MEMBERSHIP_ID = UUID.fromString("00000000-0000-0000-0000-00000000d010");

    private final TenantRepository tenants = mock(TenantRepository.class);
    private final MembershipRepository memberships = mock(MembershipRepository.class);
    private final OrganizationUnitRepository orgUnits = mock(OrganizationUnitRepository.class);
    private final EmployeeProfileRepository employees = mock(EmployeeProfileRepository.class);
    private final StudentProfileRepository students = mock(StudentProfileRepository.class);
    private final TeacherProfileRepository teachers = mock(TeacherProfileRepository.class);
    private final OrgMembershipHistoryRepository history = mock(OrgMembershipHistoryRepository.class);

    private final ProfileService service = new ProfileService(tenants, memberships, orgUnits,
            employees, students, teachers, history, new PermissionService(), mock(AuditService.class));

    private final TenantEntity school = new TenantEntity(TENANT_SCHOOL, "school-a", "学校A", "EDUCATION", null);
    private final MembershipEntity studentMembership = new MembershipEntity(MEMBERSHIP_ID,
            TENANT_SCHOOL, UUID.randomUUID(), TenantService.MEMBER_STUDENT, "ACTIVE");
    private final Map<UUID, StudentProfileEntity> studentStore = new HashMap<>();
    private final List<OrgMembershipHistoryEntity> historyStore = new ArrayList<>();

    @BeforeEach
    void setUp() {
        TenantContext.set(new TenantContext(UUID.randomUUID(), "admin-1", "STUDENT",
                TENANT_SCHOOL, "school-a", "EDUCATION", UUID.randomUUID(),
                List.of("TENANT_ADMIN"),
                Set.of(PermissionService.PROFILE_VIEW, PermissionService.PROFILE_MANAGE), Set.of()));
        when(tenants.findById(TENANT_SCHOOL)).thenReturn(Optional.of(school));
        when(memberships.findById(MEMBERSHIP_ID)).thenReturn(Optional.of(studentMembership));
        // 组织单元默认存在于本租户（单测后置的具体 stub 优先于本通用 stub）
        when(orgUnits.findById(any())).thenAnswer(inv -> Optional.of(new OrganizationUnitEntity(
                inv.getArgument(0), TENANT_SCHOOL, null, "ADMINISTRATIVE_CLASS", "c", "班级", "c", 0)));
        when(students.save(any())).thenAnswer(inv -> {
            StudentProfileEntity p = inv.getArgument(0);
            studentStore.put(p.getId(), p);
            return p;
        });
        when(students.findByMembershipId(MEMBERSHIP_ID)).thenAnswer(inv ->
                studentStore.values().stream()
                        .filter(p -> p.getMembershipId().equals(MEMBERSHIP_ID)).findFirst());
        when(history.save(any())).thenAnswer(inv -> {
            OrgMembershipHistoryEntity h = inv.getArgument(0);
            // 按 id 幂等：关窗（更新既有行）不产生重复条目
            historyStore.removeIf(x -> x.getId().equals(h.getId()));
            historyStore.add(h);
            return h;
        });
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void studentProfileRequiresEducationTenant() {
        TenantContext.set(new TenantContext(UUID.randomUUID(), "admin-2", "STUDENT",
                TENANT_CORP, "corp-a", "ENTERPRISE", UUID.randomUUID(),
                List.of("TENANT_ADMIN"),
                Set.of(PermissionService.PROFILE_VIEW, PermissionService.PROFILE_MANAGE), Set.of()));
        MembershipEntity corpStudent = new MembershipEntity(UUID.randomUUID(), TENANT_CORP,
                UUID.randomUUID(), TenantService.MEMBER_STUDENT, "ACTIVE");
        UUID corpMembershipId = corpStudent.getId();
        when(memberships.findById(corpMembershipId)).thenReturn(Optional.of(corpStudent));
        when(tenants.findById(TENANT_CORP))
                .thenReturn(Optional.of(new TenantEntity(TENANT_CORP, "corp-a", "企业A", "ENTERPRISE", null)));

        assertThatThrownBy(() -> service.createStudent(corpMembershipId, "S001", null, null, null,
                null, null, null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("PROFILE_TYPE_MISMATCH"));
    }

    @Test
    void duplicateStudentNoRejected() {
        when(students.findByTenantIdAndStudentNo(TENANT_SCHOOL, "S001"))
                .thenReturn(Optional.of(new StudentProfileEntity(UUID.randomUUID(), TENANT_SCHOOL,
                        UUID.randomUUID(), "S001", null, null, null, null, null)));

        assertThatThrownBy(() -> service.createStudent(MEMBERSHIP_ID, "S001", null, null, null,
                null, null, null))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.code()).isEqualTo("PROFILE_NO_TAKEN");
                });
    }

    @Test
    void orgUnitFromAnotherTenantRejected() {
        OrganizationUnitEntity foreign = new OrganizationUnitEntity(UUID.randomUUID(), TENANT_CORP,
                null, "COLLEGE", "cs", "计算机学院", "cs", 0);
        when(orgUnits.findById(foreign.getId())).thenReturn(Optional.of(foreign));

        assertThatThrownBy(() -> service.createStudent(MEMBERSHIP_ID, "S001", null, null,
                foreign.getId(), null, null, null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("ORG_UNIT_INVALID"));
    }

    @Test
    void transferClosesOldWindowAndOpensNew() {
        UUID classA = UUID.randomUUID();
        UUID classB = UUID.randomUUID();
        StudentProfileEntity profile = new StudentProfileEntity(UUID.randomUUID(), TENANT_SCHOOL,
                MEMBERSHIP_ID, "S001", null, null, classA, 2021, null);
        studentStore.put(profile.getId(), profile);
        OrgMembershipHistoryEntity openWindow = new OrgMembershipHistoryEntity(UUID.randomUUID(),
                TENANT_SCHOOL, MEMBERSHIP_ID, classA, ProfileService.FIELD_ADMINISTRATIVE_CLASS,
                "建档", null);
        historyStore.add(openWindow);
        when(history.findByMembershipIdAndFieldAndEffectiveToIsNull(MEMBERSHIP_ID,
                ProfileService.FIELD_ADMINISTRATIVE_CLASS))
                .thenAnswer(inv -> historyStore.stream()
                        .filter(h -> h.getEffectiveTo() == null
                                && ProfileService.FIELD_ADMINISTRATIVE_CLASS.equals(h.getField()))
                        .toList());

        service.transfer(MEMBERSHIP_ID, classB, "转班", null);

        assertThat(studentStore.get(profile.getId()).getAdministrativeClassId()).isEqualTo(classB);
        assertThat(openWindow.getEffectiveTo()).isNotNull();  // 旧窗关闭
        assertThat(historyStore).hasSize(2);                  // 新窗打开
        OrgMembershipHistoryEntity newWindow = historyStore.get(1);
        assertThat(newWindow.getOrgUnitId()).isEqualTo(classB);
        assertThat(newWindow.getEffectiveTo()).isNull();
        // 历史行归属不被改写
        assertThat(historyStore.get(0).getOrgUnitId()).isEqualTo(classA);
    }

    @Test
    void noChangeTransferWritesNoHistory() {
        UUID classA = UUID.randomUUID();
        StudentProfileEntity profile = new StudentProfileEntity(UUID.randomUUID(), TENANT_SCHOOL,
                MEMBERSHIP_ID, "S001", null, null, classA, 2021, null);
        studentStore.put(profile.getId(), profile);

        service.transfer(MEMBERSHIP_ID, classA, "no-op", null);

        assertThat(historyStore).isEmpty();
    }

    @Test
    void markGraduatedKeepsRow() {
        StudentProfileEntity profile = new StudentProfileEntity(UUID.randomUUID(), TENANT_SCHOOL,
                MEMBERSHIP_ID, "S001", null, null, null, 2021, null);
        studentStore.put(profile.getId(), profile);

        service.markGraduated(MEMBERSHIP_ID);

        assertThat(studentStore.get(profile.getId()).getStudentStatus()).isEqualTo("GRADUATED");
    }
}
