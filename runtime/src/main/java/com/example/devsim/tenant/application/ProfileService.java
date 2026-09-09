package com.example.devsim.tenant.application;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.tenant.infrastructure.EmployeeProfileEntity;
import com.example.devsim.tenant.infrastructure.EmployeeProfileRepository;
import com.example.devsim.tenant.infrastructure.MembershipEntity;
import com.example.devsim.tenant.infrastructure.MembershipRepository;
import com.example.devsim.tenant.infrastructure.OrgMembershipHistoryEntity;
import com.example.devsim.tenant.infrastructure.OrgMembershipHistoryRepository;
import com.example.devsim.tenant.infrastructure.OrganizationUnitEntity;
import com.example.devsim.tenant.infrastructure.OrganizationUnitRepository;
import com.example.devsim.tenant.infrastructure.StudentProfileEntity;
import com.example.devsim.tenant.infrastructure.StudentProfileRepository;
import com.example.devsim.tenant.infrastructure.TeacherProfileEntity;
import com.example.devsim.tenant.infrastructure.TeacherProfileRepository;
import com.example.devsim.tenant.infrastructure.TenantEntity;
import com.example.devsim.tenant.infrastructure.TenantRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * 场景身份档案（ADR-003 P3 / 设计文档 §6）：员工/学生/教师三类扩展档案。
 * 约束：档案类型必须匹配 membership.member_type 与租户类型（员工↔ENTERPRISE，
 * 学生/教师↔EDUCATION）；工号/学号/教工号在租户内唯一；组织归属变更写
 * organization_membership_history（关旧窗开新窗，不改写历史，§6.2）。
 */
@Service
@Profile("!cli")
public class ProfileService {

    /** history.field 取值：员工/教师主属部门 / 学生行政班。 */
    public static final String FIELD_PRIMARY = "PRIMARY";
    public static final String FIELD_ADMINISTRATIVE_CLASS = "ADMINISTRATIVE_CLASS";

    private final TenantRepository tenants;
    private final MembershipRepository memberships;
    private final OrganizationUnitRepository orgUnits;
    private final EmployeeProfileRepository employees;
    private final StudentProfileRepository students;
    private final TeacherProfileRepository teachers;
    private final OrgMembershipHistoryRepository history;
    private final PermissionService permissions;
    private final AuditService audit;

    public ProfileService(TenantRepository tenants, MembershipRepository memberships,
                          OrganizationUnitRepository orgUnits,
                          EmployeeProfileRepository employees, StudentProfileRepository students,
                          TeacherProfileRepository teachers, OrgMembershipHistoryRepository history,
                          PermissionService permissions, AuditService audit) {
        this.tenants = tenants;
        this.memberships = memberships;
        this.orgUnits = orgUnits;
        this.employees = employees;
        this.students = students;
        this.teachers = teachers;
        this.history = history;
        this.permissions = permissions;
        this.audit = audit;
    }

    // ---------- 创建 ----------

    @Transactional
    public ProfileView createEmployee(UUID membershipId, String employeeNo, UUID primaryOrgUnitId,
                                      String position, String jobLevel, HttpServletRequest request) {
        MembershipEntity membership = manageableMembership(membershipId);
        requireMemberType(membership, TenantService.MEMBER_EMPLOYEE);
        requireTenantType(TenantService.TYPE_ENTERPRISE, "employee profile");
        requireOrgUnitInTenant(primaryOrgUnitId, membership.getTenantId());
        if (employeeNo == null || employeeNo.isBlank()) {
            throw ApiException.badRequest("PROFILE_FIELD_REQUIRED", "employeeNo is required");
        }
        if (employees.findByMembershipId(membershipId).isPresent()) {
            throw ApiException.conflict("PROFILE_EXISTS", "Employee profile already exists", java.util.Map.of());
        }
        if (employees.findByTenantIdAndEmployeeNo(membership.getTenantId(), employeeNo).isPresent()) {
            throw ApiException.conflict("PROFILE_NO_TAKEN", "employeeNo already taken", java.util.Map.of());
        }
        EmployeeProfileEntity profile = employees.save(new EmployeeProfileEntity(UUID.randomUUID(),
                membership.getTenantId(), membershipId, employeeNo, primaryOrgUnitId, position, jobLevel));
        openHistory(membership.getTenantId(), membershipId, primaryOrgUnitId, FIELD_PRIMARY, "建档");
        audit.record("PROFILE_CREATE", "employee_profile", profile.getId().toString(),
                null, employeeNo, null, request);
        return toView(profile);
    }

    @Transactional
    public ProfileView createStudent(UUID membershipId, String studentNo, UUID collegeOrgUnitId,
                                     UUID majorOrgUnitId, UUID administrativeClassId,
                                     Integer enrollmentYear, String educationLevel,
                                     HttpServletRequest request) {
        MembershipEntity membership = manageableMembership(membershipId);
        requireMemberType(membership, TenantService.MEMBER_STUDENT);
        requireTenantType(TenantService.TYPE_EDUCATION, "student profile");
        UUID tenantId = membership.getTenantId();
        requireOrgUnitInTenant(collegeOrgUnitId, tenantId);
        requireOrgUnitInTenant(majorOrgUnitId, tenantId);
        requireOrgUnitInTenant(administrativeClassId, tenantId);
        if (studentNo == null || studentNo.isBlank()) {
            throw ApiException.badRequest("PROFILE_FIELD_REQUIRED", "studentNo is required");
        }
        if (students.findByMembershipId(membershipId).isPresent()) {
            throw ApiException.conflict("PROFILE_EXISTS", "Student profile already exists", java.util.Map.of());
        }
        if (students.findByTenantIdAndStudentNo(tenantId, studentNo).isPresent()) {
            throw ApiException.conflict("PROFILE_NO_TAKEN", "studentNo already taken", java.util.Map.of());
        }
        StudentProfileEntity profile = students.save(new StudentProfileEntity(UUID.randomUUID(),
                tenantId, membershipId, studentNo, collegeOrgUnitId, majorOrgUnitId,
                administrativeClassId, enrollmentYear, educationLevel));
        openHistory(tenantId, membershipId, administrativeClassId, FIELD_ADMINISTRATIVE_CLASS, "建档");
        audit.record("PROFILE_CREATE", "student_profile", profile.getId().toString(),
                null, studentNo, null, request);
        return toView(profile);
    }

    @Transactional
    public ProfileView createTeacher(UUID membershipId, String teacherNo, UUID primaryOrgUnitId,
                                     String title, String employmentType, HttpServletRequest request) {
        MembershipEntity membership = manageableMembership(membershipId);
        requireMemberType(membership, TenantService.MEMBER_TEACHER);
        requireTenantType(TenantService.TYPE_EDUCATION, "teacher profile");
        requireOrgUnitInTenant(primaryOrgUnitId, membership.getTenantId());
        if (teacherNo == null || teacherNo.isBlank()) {
            throw ApiException.badRequest("PROFILE_FIELD_REQUIRED", "teacherNo is required");
        }
        if (teachers.findByMembershipId(membershipId).isPresent()) {
            throw ApiException.conflict("PROFILE_EXISTS", "Teacher profile already exists", java.util.Map.of());
        }
        if (teachers.findByTenantIdAndTeacherNo(membership.getTenantId(), teacherNo).isPresent()) {
            throw ApiException.conflict("PROFILE_NO_TAKEN", "teacherNo already taken", java.util.Map.of());
        }
        TeacherProfileEntity profile = teachers.save(new TeacherProfileEntity(UUID.randomUUID(),
                membership.getTenantId(), membershipId, teacherNo, primaryOrgUnitId, title, employmentType));
        openHistory(membership.getTenantId(), membershipId, primaryOrgUnitId, FIELD_PRIMARY, "建档");
        audit.record("PROFILE_CREATE", "teacher_profile", profile.getId().toString(),
                null, teacherNo, null, request);
        return toView(profile);
    }

    // ---------- 查询 ----------

    public ProfileView ofMembership(UUID membershipId) {
        permissions.require(PermissionService.PROFILE_VIEW);
        MembershipEntity membership = memberships.findById(membershipId)
                .filter(m -> m.getTenantId().equals(TenantContext.requireTenantId()))
                .orElseThrow(() -> ApiException.notFound("MEMBERSHIP_NOT_FOUND",
                        "Membership not found: " + membershipId));
        return switch (membership.getMemberType()) {
            case TenantService.MEMBER_EMPLOYEE -> employees.findByMembershipId(membershipId)
                    .map(ProfileService::toView).orElse(null);
            case TenantService.MEMBER_STUDENT -> students.findByMembershipId(membershipId)
                    .map(ProfileService::toView).orElse(null);
            case TenantService.MEMBER_TEACHER -> teachers.findByMembershipId(membershipId)
                    .map(ProfileService::toView).orElse(null);
            default -> null;
        };
    }

    public List<OrgMembershipHistoryEntity> historyOf(UUID membershipId) {
        permissions.require(PermissionService.PROFILE_VIEW);
        UUID tenantId = TenantContext.requireTenantId();
        return history.findByTenantIdAndMembershipIdOrderByEffectiveFromDesc(tenantId, membershipId);
    }

    // ---------- 组织归属变更（转部门/转班）：关旧窗 + 开新窗，不改写历史 ----------

    @Transactional
    public void transfer(UUID membershipId, UUID newOrgUnitId, String reason, HttpServletRequest request) {
        MembershipEntity membership = manageableMembership(membershipId);
        UUID tenantId = membership.getTenantId();
        requireOrgUnitInTenant(newOrgUnitId, tenantId);
        String field;
        UUID oldOrgUnitId;
        switch (membership.getMemberType()) {
            case TenantService.MEMBER_EMPLOYEE -> {
                EmployeeProfileEntity p = employees.findByMembershipId(membershipId)
                        .orElseThrow(() -> ApiException.notFound("PROFILE_NOT_FOUND",
                                "Employee profile missing for membership: " + membershipId));
                field = FIELD_PRIMARY;
                oldOrgUnitId = p.getPrimaryOrgUnitId();
                p.moveToOrgUnit(newOrgUnitId);
                employees.save(p);
            }
            case TenantService.MEMBER_TEACHER -> {
                TeacherProfileEntity p = teachers.findByMembershipId(membershipId)
                        .orElseThrow(() -> ApiException.notFound("PROFILE_NOT_FOUND",
                                "Teacher profile missing for membership: " + membershipId));
                field = FIELD_PRIMARY;
                oldOrgUnitId = p.getPrimaryOrgUnitId();
                p.moveToOrgUnit(newOrgUnitId);
                teachers.save(p);
            }
            case TenantService.MEMBER_STUDENT -> {
                StudentProfileEntity p = students.findByMembershipId(membershipId)
                        .orElseThrow(() -> ApiException.notFound("PROFILE_NOT_FOUND",
                                "Student profile missing for membership: " + membershipId));
                field = FIELD_ADMINISTRATIVE_CLASS;
                oldOrgUnitId = p.getAdministrativeClassId();
                p.moveToClass(newOrgUnitId);
                students.save(p);
            }
            default -> throw ApiException.badRequest("PROFILE_NOT_APPLICABLE",
                    "memberType " + membership.getMemberType() + " has no org profile");
        }
        if (newOrgUnitId == null ? oldOrgUnitId == null : newOrgUnitId.equals(oldOrgUnitId)) {
            return;  // 无变化不落历史
        }
        closeOpenHistory(membershipId, field);
        openHistory(tenantId, membershipId, newOrgUnitId, field, reason);
        audit.record("MEMBER_TRANSFER", "membership", membershipId.toString(),
                String.valueOf(oldOrgUnitId), String.valueOf(newOrgUnitId), reason, request);
    }

    // ---------- 生命周期内部钩子（MemberLifecycleService 已做 MEMBER_MANAGE 鉴权，不重复检查） ----------

    /** 毕业（§12.3）：档案 GRADUATED；membership 停用由调用方负责。无档案时静默跳过。 */
    public void markGraduated(UUID membershipId) {
        students.findByMembershipId(membershipId).ifPresent(p -> {
            p.markGraduated();
            students.save(p);
        });
    }

    /** 离职（§6.2）：档案 LEFT + leftOn；membership 停用由调用方负责。员工/教师通用。 */
    public void markLeft(UUID membershipId) {
        employees.findByMembershipId(membershipId).ifPresent(p -> {
            p.markLeft(LocalDate.now());
            employees.save(p);
        });
        teachers.findByMembershipId(membershipId).ifPresent(p -> {
            p.setStatus("INACTIVE");
            teachers.save(p);
        });
    }

    // ---------- helpers ----------

    private MembershipEntity manageableMembership(UUID membershipId) {
        permissions.require(PermissionService.PROFILE_MANAGE);
        return memberships.findById(membershipId)
                .filter(m -> m.getTenantId().equals(TenantContext.requireTenantId()))
                .orElseThrow(() -> ApiException.notFound("MEMBERSHIP_NOT_FOUND",
                        "Membership not found: " + membershipId));
    }

    private void requireTenantType(String expected, String what) {
        TenantEntity tenant = tenants.findById(TenantContext.requireTenantId())
                .orElseThrow(() -> ApiException.notFound("TENANT_NOT_FOUND", "Tenant not found"));
        if (!expected.equals(tenant.getType())) {
            throw ApiException.badRequest("PROFILE_TYPE_MISMATCH",
                    what + " requires an " + expected + " workspace");
        }
    }

    private static void requireMemberType(MembershipEntity membership, String expected) {
        if (!expected.equals(membership.getMemberType())) {
            throw ApiException.badRequest("PROFILE_TYPE_MISMATCH",
                    "memberType must be " + expected + " but is " + membership.getMemberType());
        }
    }

    private void requireOrgUnitInTenant(UUID orgUnitId, UUID tenantId) {
        if (orgUnitId == null) {
            return;
        }
        orgUnits.findById(orgUnitId)
                .filter(u -> u.getTenantId().equals(tenantId))
                .orElseThrow(() -> ApiException.badRequest("ORG_UNIT_INVALID",
                        "org unit not found in current workspace: " + orgUnitId));
    }

    private void closeOpenHistory(UUID membershipId, String field) {
        for (OrgMembershipHistoryEntity open
                : history.findByMembershipIdAndFieldAndEffectiveToIsNull(membershipId, field)) {
            open.close();
            history.save(open);
        }
    }

    private void openHistory(UUID tenantId, UUID membershipId, UUID orgUnitId, String field, String reason) {
        if (orgUnitId == null) {
            return;
        }
        TenantContext ctx = TenantContext.current();
        history.save(new OrgMembershipHistoryEntity(UUID.randomUUID(), tenantId, membershipId,
                orgUnitId, field, reason, ctx == null ? null : ctx.userId()));
    }

    static ProfileView toView(EmployeeProfileEntity p) {
        return new ProfileView(p.getId(), p.getMembershipId(), "EMPLOYEE", p.getEmployeeNo(),
                p.getPrimaryOrgUnitId(), null, null, p.getPosition(), p.getJobLevel(),
                null, null, p.getEmploymentStatus(), p.getJoinedOn(), p.getLeftOn());
    }

    static ProfileView toView(StudentProfileEntity p) {
        return new ProfileView(p.getId(), p.getMembershipId(), "STUDENT", p.getStudentNo(),
                null, p.getCollegeOrgUnitId(), p.getAdministrativeClassId(), null, null,
                p.getEnrollmentYear(), p.getEducationLevel(), p.getStudentStatus(), null, null);
    }

    static ProfileView toView(TeacherProfileEntity p) {
        return new ProfileView(p.getId(), p.getMembershipId(), "TEACHER", p.getTeacherNo(),
                p.getPrimaryOrgUnitId(), null, null, null, p.getTitle(),
                null, p.getEmploymentType(), p.getStatus(), null, null);
    }

    /** 三类档案的统一视图（空字段按类型省略）；major 暂与 college 同列返回由前端按需取。 */
    public record ProfileView(UUID profileId, UUID membershipId, String profileType, String no,
                              UUID primaryOrgUnitId, UUID collegeOrgUnitId, UUID administrativeClassId,
                              String positionOrTitle, String jobLevelOrEmploymentType,
                              Integer enrollmentYear, String educationLevel, String status,
                              LocalDate joinedOn, LocalDate leftOn) {
    }
}
