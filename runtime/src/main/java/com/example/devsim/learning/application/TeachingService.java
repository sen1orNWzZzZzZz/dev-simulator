package com.example.devsim.learning.application;

import com.example.devsim.auth.infrastructure.AppUserEntity;
import com.example.devsim.auth.infrastructure.AppUserRepository;
import com.example.devsim.learning.infrastructure.AssignmentEntity;
import com.example.devsim.learning.infrastructure.AssignmentRepository;
import com.example.devsim.learning.infrastructure.GradeEntity;
import com.example.devsim.learning.infrastructure.GradeRepository;
import com.example.devsim.learning.infrastructure.LearningProgramEntity;
import com.example.devsim.learning.infrastructure.LearningProgramRepository;
import com.example.devsim.learning.infrastructure.OfferingEntity;
import com.example.devsim.learning.infrastructure.OfferingMemberEntity;
import com.example.devsim.learning.infrastructure.OfferingMemberRepository;
import com.example.devsim.learning.infrastructure.OfferingRepository;
import com.example.devsim.learning.infrastructure.SubmissionEntity;
import com.example.devsim.learning.infrastructure.SubmissionRepository;
import com.example.devsim.runtime.application.TaskRuntimeService;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.tenant.application.AuditService;
import com.example.devsim.tenant.application.PermissionService;
import com.example.devsim.tenant.application.TenantContext;
import com.example.devsim.tenant.application.TenantService;
import com.example.devsim.tenant.infrastructure.MembershipRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 教学与培训共同内核（ADR-003 P4 / 设计文档 §7、§14）：学校课程与企业培训共用。
 * 资源级角色（COURSE_OWNER/INSTRUCTOR/TA/LEARNER/GRADER）挂在 offering_member 上；
 * 租户级 COURSE_MANAGE（TENANT_OWNER/ADMIN）可直接管理全部开课。
 * §14 约束：assignment 存在时 assignment/submission/task_instance 同租户（构造即保证 +
 * 防御校验）；作者预览实例无 submission，天然不进成绩。
 */
@Service
@Profile("!cli")
public class TeachingService {

    public static final Set<String> STAFF_ROLES = Set.of(
            "COURSE_OWNER", "INSTRUCTOR", "TEACHING_ASSISTANT", "GRADER");
    private static final Set<String> OFFERING_ROLES = Set.of(
            "COURSE_OWNER", "INSTRUCTOR", "TEACHING_ASSISTANT", "LEARNER", "GRADER");

    private final LearningProgramRepository programs;
    private final OfferingRepository offerings;
    private final OfferingMemberRepository offeringMembers;
    private final AssignmentRepository assignments;
    private final SubmissionRepository submissions;
    private final GradeRepository grades;
    private final AppUserRepository users;
    private final MembershipRepository memberships;
    private final TaskRuntimeService runtime;
    private final TaskInstanceRepository instances;
    private final PermissionService permissions;
    private final AuditService audit;

    public TeachingService(LearningProgramRepository programs, OfferingRepository offerings,
                           OfferingMemberRepository offeringMembers, AssignmentRepository assignments,
                           SubmissionRepository submissions, GradeRepository grades,
                           AppUserRepository users, MembershipRepository memberships,
                           TaskRuntimeService runtime, TaskInstanceRepository instances,
                           PermissionService permissions, AuditService audit) {
        this.programs = programs;
        this.offerings = offerings;
        this.offeringMembers = offeringMembers;
        this.assignments = assignments;
        this.submissions = submissions;
        this.grades = grades;
        this.users = users;
        this.memberships = memberships;
        this.runtime = runtime;
        this.instances = instances;
        this.permissions = permissions;
        this.audit = audit;
    }

    // ---------- 课程/培训项目 ----------

    public List<ProgramView> listPrograms() {
        return programs.findByTenantIdOrderByCreatedAtDesc(TenantContext.requireTenantId())
                .stream().map(TeachingService::toView).toList();
    }

    @Transactional
    public ProgramView createProgram(String code, String name, String description,
                                     HttpServletRequest request) {
        permissions.require(PermissionService.COURSE_MANAGE);
        UUID tenantId = TenantContext.requireTenantId();
        if (code == null || code.isBlank() || name == null || name.isBlank()) {
            throw ApiException.badRequest("PROGRAM_FIELD_REQUIRED", "code and name are required");
        }
        programs.findByTenantIdAndCode(tenantId, code).ifPresent(p -> {
            throw ApiException.conflict("PROGRAM_CODE_TAKEN", "Program code already exists", Map.of());
        });
        LearningProgramEntity program = programs.save(new LearningProgramEntity(UUID.randomUUID(),
                tenantId, code, name, description, TenantContext.require().userId()));
        audit.record("PROGRAM_CREATE", "learning_program", program.getId().toString(),
                null, code, null, request);
        return toView(program);
    }

    // ---------- 开课/批次 ----------

    public List<OfferingView> listOfferings(UUID programId) {
        return offerings.findByTenantIdAndProgramIdOrderByCreatedAtDesc(
                        TenantContext.requireTenantId(), programId)
                .stream().map(TeachingService::toView).toList();
    }

    @Transactional
    public OfferingView createOffering(UUID programId, String code, String name,
                                       LocalDate startsOn, LocalDate endsOn,
                                       HttpServletRequest request) {
        permissions.require(PermissionService.COURSE_MANAGE);
        UUID tenantId = TenantContext.requireTenantId();
        loadProgram(programId, tenantId);
        if (code == null || code.isBlank() || name == null || name.isBlank()) {
            throw ApiException.badRequest("OFFERING_FIELD_REQUIRED", "code and name are required");
        }
        OfferingEntity offering = offerings.save(new OfferingEntity(UUID.randomUUID(), tenantId,
                programId, code, name, startsOn, endsOn));
        // 创建人自动成为课程负责人（§6.4：教师档案不自动授予课程权限，但显式创建者例外记录于此）
        offeringMembers.save(new OfferingMemberEntity(UUID.randomUUID(), tenantId, offering.getId(),
                TenantContext.require().userId(), "COURSE_OWNER"));
        audit.record("OFFERING_CREATE", "offering", offering.getId().toString(),
                null, code, null, request);
        return toView(offering);
    }

    // ---------- 开课成员 ----------

    public List<OfferingMemberView> listOfferingMembers(UUID offeringId) {
        UUID tenantId = TenantContext.requireTenantId();
        requireStaffOrManage(offeringId, tenantId);
        return offeringMembers.findByTenantIdAndOfferingId(tenantId, offeringId).stream()
                .map(m -> new OfferingMemberView(m.getId(), m.getUserId(),
                        users.findById(m.getUserId()).map(AppUserEntity::getUsername).orElse("?"),
                        m.getRole(), m.getStatus()))
                .toList();
    }

    @Transactional
    public OfferingMemberView addOfferingMember(UUID offeringId, String username, String role,
                                                HttpServletRequest request) {
        UUID tenantId = TenantContext.requireTenantId();
        requireStaffOrManage(offeringId, tenantId);
        if (!OFFERING_ROLES.contains(role)) {
            throw ApiException.badRequest("OFFERING_ROLE_INVALID", "role must be one of " + OFFERING_ROLES);
        }
        AppUserEntity user = users.findByUsername(username)
                .orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "User not found: " + username));
        // 成员必须是本租户 ACTIVE 成员（课程成员 ⊂ 租户成员）
        memberships.findByTenantIdAndUserId(tenantId, user.getId())
                .filter(m -> TenantService.STATUS_ACTIVE.equals(m.getStatus()))
                .orElseThrow(() -> ApiException.badRequest("NOT_TENANT_MEMBER",
                        username + " is not an ACTIVE member of this workspace"));
        if (offeringMembers.findByOfferingIdAndUserIdAndRole(offeringId, user.getId(), role).isPresent()) {
            throw ApiException.conflict("OFFERING_MEMBER_EXISTS",
                    "User already has role " + role + " in this offering", Map.of());
        }
        OfferingMemberEntity member = offeringMembers.save(new OfferingMemberEntity(UUID.randomUUID(),
                tenantId, offeringId, user.getId(), role));
        audit.record("OFFERING_MEMBER_ADD", "offering", offeringId.toString(),
                null, username + " as " + role, null, request);
        return new OfferingMemberView(member.getId(), user.getId(), username, role, member.getStatus());
    }

    // ---------- 作业 ----------

    public List<AssignmentView> listAssignments(UUID offeringId) {
        UUID tenantId = TenantContext.requireTenantId();
        OfferingEntity offering = loadOffering(offeringId, tenantId);
        // 学员也可见（只看 PUBLISHED 由前端/学员端点区分；staff 全量）
        return assignments.findByTenantIdAndOfferingIdOrderByCreatedAtDesc(tenantId, offering.getId())
                .stream().map(TeachingService::toView).toList();
    }

    @Transactional
    public AssignmentView createAssignment(UUID offeringId, String title, UUID releaseId,
                                           String instructions, Instant dueAt, Integer maxScore,
                                           HttpServletRequest request) {
        UUID tenantId = TenantContext.requireTenantId();
        loadOffering(offeringId, tenantId);
        requireStaffOrManage(offeringId, tenantId);
        if (title == null || title.isBlank() || releaseId == null) {
            throw ApiException.badRequest("ASSIGNMENT_FIELD_REQUIRED", "title and releaseId are required");
        }
        AssignmentEntity assignment = assignments.save(new AssignmentEntity(UUID.randomUUID(), tenantId,
                offeringId, title, releaseId, instructions, dueAt,
                maxScore == null ? 100 : maxScore, TenantContext.require().userId()));
        audit.record("ASSIGNMENT_CREATE", "assignment", assignment.getId().toString(),
                null, title, null, request);
        return toView(assignment);
    }

    @Transactional
    public AssignmentView publishAssignment(UUID assignmentId, HttpServletRequest request) {
        UUID tenantId = TenantContext.requireTenantId();
        AssignmentEntity assignment = loadAssignment(assignmentId, tenantId);
        requireStaffOrManage(assignment.getOfferingId(), tenantId);
        String before = assignment.getStatus();
        assignment.publish();
        assignments.save(assignment);
        audit.record("ASSIGNMENT_PUBLISH", "assignment", assignmentId.toString(),
                before, "PUBLISHED", null, request);
        return toView(assignment);
    }

    /** 学员视角：我所在开课的全部 PUBLISHED 作业。 */
    public List<AssignmentView> myAssignments() {
        TenantContext ctx = TenantContext.require();
        List<UUID> myOfferingIds = offeringMembers
                .findByTenantIdAndUserIdAndStatus(ctx.tenantId(), ctx.userId(), "ACTIVE")
                .stream().map(OfferingMemberEntity::getOfferingId).distinct().toList();
        return myOfferingIds.stream()
                .flatMap(oid -> assignments.findByTenantIdAndOfferingIdOrderByCreatedAtDesc(
                        ctx.tenantId(), oid).stream())
                .filter(a -> "PUBLISHED".equals(a.getStatus()))
                .map(TeachingService::toView)
                .toList();
    }

    // ---------- 提交：从作业启动实验实例 ----------

    /** 学员视角：我的全部提交（含成绩，已发布成绩对本人可见）。 */
    public List<SubmissionView> mySubmissions() {
        TenantContext ctx = TenantContext.require();
        return submissions.findByTenantIdAndUserId(ctx.tenantId(), ctx.userId()).stream()
                .map(s -> toView(s, grades.findBySubmissionId(s.getId()).orElse(null)))
                .toList();
    }

    /**
     * 学员从作业启动实例（§14）：实例归属课程所在租户（当前工作空间即课程租户），
     * usage_purpose = COURSE_ASSIGNMENT（学校）/ EMPLOYEE_TRAINING（企业），
     * assignment/submission/instance 三行同租户。
     */
    @Transactional
    public SubmissionView startAssignment(UUID assignmentId, String idempotencyKey,
                                          HttpServletRequest request) {
        TenantContext ctx = TenantContext.require();
        AssignmentEntity assignment = loadAssignment(assignmentId, ctx.tenantId());
        // 先鉴权后状态校验：不向非学员泄露作业的发布状态
        requireOfferingRole(assignment.getOfferingId(), ctx.tenantId(), ctx.userId(), Set.of("LEARNER"));
        if (!"PUBLISHED".equals(assignment.getStatus())) {
            throw ApiException.conflict("ASSIGNMENT_NOT_PUBLISHED",
                    "Assignment is " + assignment.getStatus(), Map.of());
        }
        // 首期每学员每作业一条提交（uk(assignment_id, user_id) 兜底幂等）
        SubmissionEntity submission = submissions
                .findByAssignmentIdAndUserId(assignmentId, ctx.userId())
                .orElseGet(() -> submissions.save(new SubmissionEntity(UUID.randomUUID(),
                        ctx.tenantId(), assignmentId, ctx.userId())));
        var view = runtime.start(ctx.username(), assignment.getReleaseId(),
                idempotencyKey != null ? idempotencyKey : "assignment-" + submission.getId());
        TaskInstanceEntity instance = instances.findById(view.instanceId())
                .orElseThrow(() -> ApiException.notFound("TASK_STATE_NOT_FOUND", "Instance missing"));
        // §14 防御校验：三行同租户
        if (!ctx.tenantId().equals(instance.getTenantId())) {
            throw new IllegalStateException("instance tenant mismatch: " + instance.getTenantId());
        }
        instance.attachTeachingContext(usagePurposeOf(ctx.tenantType()), assignmentId, submission.getId());
        instances.save(instance);
        submission.attachInstance(instance.getId());
        submissions.save(submission);
        audit.record("SUBMISSION_START", "submission", submission.getId().toString(),
                null, "assignment=" + assignmentId + " instance=" + instance.getId(), null, request);
        return toView(submission, null);
    }

    @Transactional
    public SubmissionView submit(UUID submissionId, HttpServletRequest request) {
        TenantContext ctx = TenantContext.require();
        SubmissionEntity submission = loadSubmission(submissionId, ctx.tenantId());
        if (!submission.getUserId().equals(ctx.userId())) {
            throw new ApiException("SUBMISSION_NOT_YOURS", HttpStatus.FORBIDDEN,
                    "Only the owner can submit", null);
        }
        if (!"IN_PROGRESS".equals(submission.getStatus())) {
            throw ApiException.conflict("SUBMISSION_STATE_CONFLICT",
                    "Submission is " + submission.getStatus(), Map.of());
        }
        submission.submit();
        submissions.save(submission);
        audit.record("SUBMISSION_SUBMIT", "submission", submissionId.toString(),
                "IN_PROGRESS", "SUBMITTED", null, request);
        return toView(submission, null);
    }

    // ---------- 成绩 ----------

    public List<SubmissionView> submissionsOf(UUID assignmentId) {
        UUID tenantId = TenantContext.requireTenantId();
        AssignmentEntity assignment = loadAssignment(assignmentId, tenantId);
        requireStaffOrManage(assignment.getOfferingId(), tenantId);
        return submissions.findByTenantIdAndAssignmentId(tenantId, assignmentId).stream()
                .map(s -> toView(s, grades.findBySubmissionId(s.getId()).orElse(null)))
                .toList();
    }

    /** 评分/改分（§15：首次 GRADE_PUBLISH，修改 GRADE_MODIFY，均落审计）。 */
    @Transactional
    public SubmissionView grade(UUID submissionId, BigDecimal score, String comment,
                                HttpServletRequest request) {
        TenantContext ctx = TenantContext.require();
        SubmissionEntity submission = loadSubmission(submissionId, ctx.tenantId());
        AssignmentEntity assignment = loadAssignment(submission.getAssignmentId(), ctx.tenantId());
        requireStaffOrManage(assignment.getOfferingId(), ctx.tenantId());
        if ("IN_PROGRESS".equals(submission.getStatus())) {
            throw ApiException.conflict("SUBMISSION_STATE_CONFLICT",
                    "Submission not yet submitted", Map.of());
        }
        if (score == null || score.signum() < 0 || score.intValue() > assignment.getMaxScore()) {
            throw ApiException.badRequest("GRADE_SCORE_INVALID",
                    "score must be between 0 and " + assignment.getMaxScore());
        }
        GradeEntity existing = grades.findBySubmissionId(submissionId).orElse(null);
        if (existing == null) {
            grades.save(new GradeEntity(UUID.randomUUID(), ctx.tenantId(), submissionId, score,
                    ctx.userId(), comment));
            audit.record("GRADE_PUBLISH", "submission", submissionId.toString(),
                    null, "score=" + score, null, request);
        } else {
            String before = "score=" + existing.getScore();
            existing.revise(score, ctx.userId(), comment);
            grades.save(existing);
            audit.record("GRADE_MODIFY", "submission", submissionId.toString(),
                    before, "score=" + score, null, request);
        }
        submission.markGraded();
        submissions.save(submission);
        return toView(submission, grades.findBySubmissionId(submissionId).orElse(null));
    }

    // ---------- helpers ----------

    private LearningProgramEntity loadProgram(UUID programId, UUID tenantId) {
        return programs.findById(programId)
                .filter(p -> p.getTenantId().equals(tenantId))
                .orElseThrow(() -> ApiException.notFound("PROGRAM_NOT_FOUND",
                        "Program not found: " + programId));
    }

    private OfferingEntity loadOffering(UUID offeringId, UUID tenantId) {
        return offerings.findById(offeringId)
                .filter(o -> o.getTenantId().equals(tenantId))
                .orElseThrow(() -> ApiException.notFound("OFFERING_NOT_FOUND",
                        "Offering not found: " + offeringId));
    }

    private AssignmentEntity loadAssignment(UUID assignmentId, UUID tenantId) {
        return assignments.findById(assignmentId)
                .filter(a -> a.getTenantId().equals(tenantId))
                .orElseThrow(() -> ApiException.notFound("ASSIGNMENT_NOT_FOUND",
                        "Assignment not found: " + assignmentId));
    }

    private SubmissionEntity loadSubmission(UUID submissionId, UUID tenantId) {
        return submissions.findById(submissionId)
                .filter(s -> s.getTenantId().equals(tenantId))
                .orElseThrow(() -> ApiException.notFound("SUBMISSION_NOT_FOUND",
                        "Submission not found: " + submissionId));
    }

    /** 教学人员（COURSE_OWNER/INSTRUCTOR/TA/GRADER）或持 COURSE_MANAGE 的租户管理员。 */
    private void requireStaffOrManage(UUID offeringId, UUID tenantId) {
        if (permissions.has(PermissionService.COURSE_MANAGE)) {
            return;
        }
        requireOfferingRole(offeringId, tenantId, TenantContext.require().userId(), STAFF_ROLES);
    }

    private void requireOfferingRole(UUID offeringId, UUID tenantId, UUID userId, Set<String> roles) {
        boolean has = offeringMembers.findByTenantIdAndOfferingId(tenantId, offeringId).stream()
                .anyMatch(m -> m.getUserId().equals(userId)
                        && "ACTIVE".equals(m.getStatus()) && roles.contains(m.getRole()));
        if (!has && !TenantContext.require().isPlatformAdmin()) {
            throw new ApiException("OFFERING_ACCESS_DENIED", HttpStatus.FORBIDDEN,
                    "Requires one of " + roles + " in this offering", null);
        }
    }

    private static String usagePurposeOf(String tenantType) {
        return TenantService.TYPE_EDUCATION.equals(tenantType)
                ? "COURSE_ASSIGNMENT" : "EMPLOYEE_TRAINING";
    }

    static ProgramView toView(LearningProgramEntity p) {
        return new ProgramView(p.getId(), p.getCode(), p.getName(), p.getDescription(), p.getStatus());
    }

    static OfferingView toView(OfferingEntity o) {
        return new OfferingView(o.getId(), o.getProgramId(), o.getCode(), o.getName(), o.getStatus(),
                o.getStartsOn(), o.getEndsOn());
    }

    static AssignmentView toView(AssignmentEntity a) {
        return new AssignmentView(a.getId(), a.getOfferingId(), a.getTitle(), a.getReleaseId(),
                a.getInstructions(), a.getDueAt(), a.getMaxScore(), a.getStatus());
    }

    private SubmissionView toView(SubmissionEntity s, GradeEntity g) {
        return new SubmissionView(s.getId(), s.getAssignmentId(), s.getUserId(),
                users.findById(s.getUserId()).map(AppUserEntity::getUsername).orElse("?"),
                s.getTaskInstanceId(), s.getStatus(), s.getSubmittedAt(),
                g == null ? null : new GradeView(g.getScore(), g.getComment(), g.getGradedAt()));
    }

    public record ProgramView(UUID id, String code, String name, String description, String status) {
    }

    public record OfferingView(UUID id, UUID programId, String code, String name, String status,
                               LocalDate startsOn, LocalDate endsOn) {
    }

    public record OfferingMemberView(UUID id, UUID userId, String username, String role, String status) {
    }

    public record AssignmentView(UUID id, UUID offeringId, String title, UUID releaseId,
                                 String instructions, Instant dueAt, int maxScore, String status) {
    }

    public record SubmissionView(UUID id, UUID assignmentId, UUID userId, String username,
                                 UUID taskInstanceId, String status, Instant submittedAt,
                                 GradeView grade) {
    }

    public record GradeView(BigDecimal score, String comment, Instant gradedAt) {
    }
}
