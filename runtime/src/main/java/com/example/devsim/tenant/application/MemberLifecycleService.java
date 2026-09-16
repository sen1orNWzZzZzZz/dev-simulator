package com.example.devsim.tenant.application;

import com.example.devsim.auth.infrastructure.AppUserEntity;
import com.example.devsim.auth.infrastructure.AppUserRepository;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.tenant.infrastructure.MembershipEntity;
import com.example.devsim.tenant.infrastructure.MembershipRepository;
import com.example.devsim.tenant.infrastructure.OrganizationUnitEntity;
import com.example.devsim.tenant.infrastructure.OrganizationUnitRepository;
import com.example.devsim.tenant.infrastructure.TenantRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 成员生命周期（ADR-003 P3 / 设计文档 §13C、§16.1-4/5）：
 * 邀请（INVITED + 一次性令牌，被邀请人接受后 ACTIVE）、CSV 批量导入（逐行独立事务，
 * 错误行报告不影响成功行；已存在成员跳过——幂等）、毕业/离职（档案状态迁移 +
 * membership 停用 SUSPENDED，历史数据保留不物理删除，§12.3）。
 */
@Service
@Profile("!cli")
public class MemberLifecycleService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final MembershipRepository memberships;
    private final TenantRepository tenants;
    private final AppUserRepository users;
    private final OrganizationUnitRepository orgUnits;
    private final TenantService tenantService;
    private final TenantAdminService adminService;
    private final ProfileService profileService;
    private final PermissionService permissions;
    private final AuditService audit;
    private final RoleGrantPolicy roleGrantPolicy;

    public MemberLifecycleService(MembershipRepository memberships, TenantRepository tenants,
                                  AppUserRepository users, OrganizationUnitRepository orgUnits,
                                  TenantService tenantService, TenantAdminService adminService,
                                  ProfileService profileService, PermissionService permissions,
                                  AuditService audit, RoleGrantPolicy roleGrantPolicy) {
        this.memberships = memberships;
        this.tenants = tenants;
        this.users = users;
        this.orgUnits = orgUnits;
        this.tenantService = tenantService;
        this.adminService = adminService;
        this.profileService = profileService;
        this.permissions = permissions;
        this.audit = audit;
        this.roleGrantPolicy = roleGrantPolicy;
    }

    // ---------- 邀请 ----------

    /**
     * 邀请已有账号的用户加入当前工作空间（§19-10：首期无邮件通道，令牌由管理员带外交付）。
     * 已有 INVITED 成员关系时换发令牌；ACTIVE/SUSPENDED 报冲突。
     */
    @Transactional
    public InviteView invite(UUID tenantId, String username, String memberType,
                             List<String> roleCodes, HttpServletRequest request) {
        permissions.require(PermissionService.MEMBER_MANAGE);
        requireManageable(tenantId);
        if (username == null || username.isBlank()) {
            throw ApiException.badRequest("USER_FIELD_REQUIRED", "username is required");
        }
        AppUserEntity user = users.findByUsername(username)
                .orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND",
                        "User not found: " + username + "（可先注册或用成员添加直接建号）"));
        MembershipEntity membership = memberships.findByTenantIdAndUserId(tenantId, user.getId())
                .orElse(null);
        if (membership != null && !"INVITED".equals(membership.getStatus())) {
            throw ApiException.conflict("MEMBERSHIP_EXISTS",
                    "User already has membership in status " + membership.getStatus(), Map.of());
        }
        if (membership == null) {
            membership = new MembershipEntity(UUID.randomUUID(), tenantId, user.getId(),
                    memberType == null ? defaultMemberType(tenantId) : memberType, "INVITED");
        }
        membership.markInvited(newToken(), TenantContext.require().userId());
        memberships.save(membership);
        for (String roleCode : roleCodes == null ? List.<String>of() : roleCodes) {
            // Epic 0 RoleGrantPolicy：邀请授角同样受等级约束
            roleGrantPolicy.assertGrantable(roleCode);
            tenantService.grantIfMissing(membership.getId(), roleCode, TenantContext.require().userId());
        }
        audit.record("MEMBER_INVITE", "membership", membership.getId().toString(),
                null, username + " as " + membership.getMemberType(), null, request);
        return new InviteView(membership.getId(), username, membership.getInviteToken());
    }

    /** 当前用户收到的待接受邀请（含租户名，供前端展示）。 */
    public List<InvitationView> myInvitations() {
        UUID userId = TenantContext.require().userId();
        return memberships.findByUserIdAndStatus(userId, "INVITED").stream()
                .map(m -> new InvitationView(m.getId(), m.getInviteToken(),
                        tenants.findById(m.getTenantId()).map(t -> t.getName()).orElse("?"),
                        m.getMemberType()))
                .toList();
    }

    /** 接受邀请：令牌定位 + 必须是本人的成员关系（令牌一次性，接受后作废）。 */
    @Transactional
    public void acceptInvitation(String token, HttpServletRequest request) {
        TenantContext ctx = TenantContext.require();
        MembershipEntity membership = memberships.findByInviteToken(token)
                .orElseThrow(() -> ApiException.notFound("INVITE_NOT_FOUND", "Invitation not found"));
        if (!membership.getUserId().equals(ctx.userId())) {
            throw new ApiException("INVITE_NOT_YOURS", org.springframework.http.HttpStatus.FORBIDDEN,
                    "Invitation belongs to another user", null);
        }
        membership.acceptInvitation();
        memberships.save(membership);
        audit.record("MEMBER_INVITE_ACCEPT", "membership", membership.getId().toString(),
                "INVITED", "ACTIVE", null, request);
    }

    // ---------- CSV 批量导入 ----------

    /**
     * CSV 导入（§16.1-4）：逐行调用 addMember（各自独立事务），行格式：
     * {@code username,displayName,password,memberType,role1|role2,profileNo,orgUnitCode}
     * 后两列可选：profileNo=工号/学号/教工号，orgUnitCode=主属部门/行政班编码。
     * 已是成员的行跳过（幂等）；错误行进报告不中断整批。
     */
    public ImportResult importCsv(UUID tenantId, String csv, HttpServletRequest request) {
        permissions.require(PermissionService.MEMBER_IMPORT);
        // Epic 0：能力开关在应用服务强制——未授予 MEMBER_IMPORT 能力的租户不能批量导入
        permissions.requireAnyCapability("MEMBER_IMPORT");
        requireManageable(tenantId);
        if (csv == null || csv.isBlank()) {
            throw ApiException.badRequest("IMPORT_EMPTY", "CSV content is empty");
        }
        List<ImportRowError> errors = new ArrayList<>();
        int succeeded = 0;
        int skipped = 0;
        int lineNo = 0;
        for (String rawLine : csv.split("\\R")) {
            lineNo++;
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#") || line.toLowerCase().startsWith("username,")) {
                continue;  // 空行/注释/表头
            }
            String[] cols = line.split(",", -1);
            if (cols.length < 1 || cols[0].isBlank()) {
                errors.add(new ImportRowError(lineNo, "", "username column empty"));
                continue;
            }
            String username = cols[0].trim();
            try {
                String displayName = col(cols, 1);
                String password = col(cols, 2);
                String memberType = col(cols, 3);
                List<String> roles = col(cols, 4) == null ? List.of()
                        : List.of(col(cols, 4).split("\\|"));
                var existing = users.findByUsername(username)
                        .flatMap(u -> memberships.findByTenantIdAndUserId(tenantId, u.getId()));
                if (existing.isPresent()) {
                    skipped++;
                    continue;
                }
                var member = adminService.addMember(tenantId, username, displayName,
                        password == null || password.isBlank() ? null : password,
                        memberType == null || memberType.isBlank() ? defaultMemberType(tenantId) : memberType,
                        roles, request);
                createProfileFromRow(tenantId, member.membershipId(), memberType, col(cols, 5), col(cols, 6));
                succeeded++;
            } catch (ApiException e) {
                errors.add(new ImportRowError(lineNo, username, e.code() + ": " + e.getMessage()));
            }
        }
        audit.record("MEMBER_IMPORT", "tenant", tenantId.toString(),
                null, "succeeded=" + succeeded + " skipped=" + skipped + " failed=" + errors.size(),
                null, request);
        return new ImportResult(succeeded, skipped, errors);
    }

    /** 按行内 profileNo/orgUnitCode 补建档案；档案失败回滚该成员行（同事务）。 */
    private void createProfileFromRow(UUID tenantId, UUID membershipId, String memberType,
                                      String profileNo, String orgUnitCode) {
        if (profileNo == null || profileNo.isBlank()) {
            return;
        }
        UUID orgUnitId = null;
        if (orgUnitCode != null && !orgUnitCode.isBlank()) {
            orgUnitId = orgUnits.findByTenantIdOrderByPath(tenantId).stream()
                    .filter(u -> u.getCode().equals(orgUnitCode))
                    .map(OrganizationUnitEntity::getId)
                    .findFirst()
                    .orElseThrow(() -> ApiException.badRequest("ORG_UNIT_INVALID",
                            "org unit code not found: " + orgUnitCode));
        }
        String type = memberType == null ? "" : memberType;
        switch (type) {
            case TenantService.MEMBER_EMPLOYEE ->
                    profileService.createEmployee(membershipId, profileNo, orgUnitId, null, null, null);
            case TenantService.MEMBER_STUDENT ->
                    profileService.createStudent(membershipId, profileNo, null, null, orgUnitId, null, null, null);
            case TenantService.MEMBER_TEACHER ->
                    profileService.createTeacher(membershipId, profileNo, orgUnitId, null, null, null);
            default -> { /* 无档案类型 */ }
        }
    }

    // ---------- 毕业 / 离职（§12.3：停用成员关系，保留历史） ----------

    @Transactional
    public void graduate(UUID tenantId, UUID membershipId, String reason, HttpServletRequest request) {
        permissions.require(PermissionService.MEMBER_MANAGE);
        requireManageable(tenantId);
        MembershipEntity membership = memberships.findById(membershipId)
                .filter(m -> m.getTenantId().equals(tenantId))
                .orElseThrow(() -> ApiException.notFound("MEMBERSHIP_NOT_FOUND",
                        "Membership not found: " + membershipId));
        if (!TenantService.MEMBER_STUDENT.equals(membership.getMemberType())) {
            throw ApiException.badRequest("MEMBER_TYPE_MISMATCH", "graduate applies to STUDENT members");
        }
        profileService.markGraduated(membershipId);
        membership.setStatus("SUSPENDED");
        memberships.save(membership);
        audit.record("MEMBER_GRADUATE", "membership", membershipId.toString(),
                "ACTIVE", "SUSPENDED(student GRADUATED)", reason, request);
    }

    @Transactional
    public void leave(UUID tenantId, UUID membershipId, String reason, HttpServletRequest request) {
        permissions.require(PermissionService.MEMBER_MANAGE);
        requireManageable(tenantId);
        MembershipEntity membership = memberships.findById(membershipId)
                .filter(m -> m.getTenantId().equals(tenantId))
                .orElseThrow(() -> ApiException.notFound("MEMBERSHIP_NOT_FOUND",
                        "Membership not found: " + membershipId));
        roleGrantPolicy.assertNotLastActiveOwner(tenantId, membership, "SUSPENDED");
        profileService.markLeft(membershipId);
        membership.setStatus("SUSPENDED");
        memberships.save(membership);
        audit.record("MEMBER_LEAVE", "membership", membershipId.toString(),
                "ACTIVE", "SUSPENDED(employee LEFT)", reason, request);
    }

    // ---------- helpers ----------

    private void requireManageable(UUID tenantId) {
        TenantContext ctx = TenantContext.require();
        if (!ctx.isPlatformAdmin() && !ctx.tenantId().equals(tenantId)) {
            throw new ApiException("TENANT_ACCESS_DENIED", org.springframework.http.HttpStatus.FORBIDDEN,
                    "Manage operations are limited to the current workspace", null);
        }
    }

    private String defaultMemberType(UUID tenantId) {
        String type = tenants.findById(tenantId).map(t -> t.getType()).orElse(null);
        return TenantService.TYPE_EDUCATION.equals(type)
                ? TenantService.MEMBER_STUDENT : TenantService.MEMBER_EMPLOYEE;
    }

    private static String col(String[] cols, int i) {
        if (i >= cols.length) {
            return null;
        }
        String v = cols[i].trim();
        return v.isEmpty() ? null : v;
    }

    private static String newToken() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public record InviteView(UUID membershipId, String username, String inviteToken) {
    }

    public record InvitationView(UUID membershipId, String inviteToken, String tenantName,
                                 String memberType) {
    }

    public record ImportRowError(int line, String username, String error) {
    }

    public record ImportResult(int succeeded, int skipped, List<ImportRowError> errors) {
    }
}
