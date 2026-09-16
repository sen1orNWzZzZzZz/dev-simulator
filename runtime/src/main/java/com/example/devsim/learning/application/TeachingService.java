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
import org.springframework.dao.DataIntegrityViolationException;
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
    private final SubmissionCreator submissionCreator;
    private final GradeRepository grades;
    private final AppUserRepository users;
    private final MembershipRepository memberships;
    private final TaskRuntimeService runtime;
    private final TaskInstanceRepository instances;
    private final com.example.devsim.task.infrastructure.TaskReleaseRepository releases;
    private final PermissionService permissions;
    private final AuditService audit;
    private final com.example.devsim.tenant.application.TenantService tenantService;

    public TeachingService(LearningProgramRepository programs, OfferingRepository offerings,
                           OfferingMemberRepository offeringMembers, AssignmentRepository assignments,
                           SubmissionRepository submissions, SubmissionCreator submissionCreator,
                           GradeRepository grades,
                           AppUserRepository users, MembershipRepository memberships,
                           TaskRuntimeService runtime, TaskInstanceRepository instances,
                           com.example.devsim.task.infrastructure.TaskReleaseRepository releases,
                           PermissionService permissions, AuditService audit,
                           com.example.devsim.tenant.application.TenantService tenantService) {
        this.programs = programs;
        this.offerings = offerings;
        this.offeringMembers = offeringMembers;
        this.assignments = assignments;
        this.submissions = submissions;
        this.submissionCreator = submissionCreator;
        this.grades = grades;
        this.users = users;
        this.memberships = memberships;
        this.runtime = runtime;
        this.instances = instances;
        this.releases = releases;
        this.permissions = permissions;
        this.audit = audit;
        this.tenantService = tenantService;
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
        permissions.requireAnyCapability("COURSE_MANAGEMENT", "TRAINING_MANAGEMENT");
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
        permissions.requireAnyCapability("COURSE_MANAGEMENT", "TRAINING_MANAGEMENT");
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
        // Epic 0 权限底座：学员不得读取 DRAFT 作业（原先靠前端过滤，服务端原样下发）。
        boolean staff = isStaffOrManage(offering.getId(), tenantId, TenantContext.require().userId());
        return assignments.findByTenantIdAndOfferingIdOrderByCreatedAtDesc(tenantId, offering.getId())
                .stream()
                .filter(a -> staff || "PUBLISHED".equals(a.getStatus()))
                .map(TeachingService::toView).toList();
    }

    @Transactional
    public AssignmentView createAssignment(UUID offeringId, String title, UUID releaseId,
                                           String instructions, Instant availableAt, Instant dueAt,
                                           Instant lateUntil, Integer maxScore, Integer attemptLimit,
                                           String submitPolicy, HttpServletRequest request) {
        UUID tenantId = TenantContext.requireTenantId();
        loadOffering(offeringId, tenantId);
        requireStaffOrManage(offeringId, tenantId);
        permissions.requireAnyCapability("COURSE_MANAGEMENT", "TRAINING_MANAGEMENT",
                "ASSIGNMENT_MANAGEMENT");
        if (title == null || title.isBlank() || releaseId == null) {
            throw ApiException.badRequest("ASSIGNMENT_FIELD_REQUIRED", "title and releaseId are required");
        }
        // BE-001：作业只能绑定本租户或平台作用域的 release（创建期即校验归属；
        // PUBLISHED 状态在发布动作时再校验——创建时允许先绑 TESTED 候选的便利不开放，保持严格）
        loadReleaseVisible(releaseId, tenantId);
        if (dueAt != null && lateUntil != null && lateUntil.isBefore(dueAt)) {
            throw ApiException.badRequest("ASSIGNMENT_TIME_ORDER_INVALID",
                    "lateUntil must not be earlier than dueAt");
        }
        if (availableAt != null && dueAt != null && availableAt.isAfter(dueAt)) {
            throw ApiException.badRequest("ASSIGNMENT_TIME_ORDER_INVALID",
                    "availableAt must not be later than dueAt");
        }
        AssignmentEntity assignment = assignments.save(new AssignmentEntity(UUID.randomUUID(), tenantId,
                offeringId, title, releaseId, instructions, availableAt, dueAt, lateUntil,
                maxScore == null ? 100 : maxScore, attemptLimit, submitPolicy,
                TenantContext.require().userId()));
        audit.record("ASSIGNMENT_CREATE", "assignment", assignment.getId().toString(),
                null, title, null, request);
        return toView(assignment);
    }

    @Transactional
    public AssignmentView publishAssignment(UUID assignmentId, HttpServletRequest request) {
        UUID tenantId = TenantContext.requireTenantId();
        AssignmentEntity assignment = loadAssignment(assignmentId, tenantId);
        requireStaffOrManage(assignment.getOfferingId(), tenantId);
        permissions.requireAnyCapability("COURSE_MANAGEMENT", "TRAINING_MANAGEMENT",
                "ASSIGNMENT_MANAGEMENT");
        // BE-001 §7.2 不变量 1：发布作业只能绑定 PUBLISHED 且可见的 Release
        var release = loadReleaseVisible(assignment.getReleaseId(), tenantId);
        if (!"PUBLISHED".equals(release.getStatus())) {
            throw ApiException.conflict("ASSIGNMENT_RELEASE_NOT_PUBLISHED",
                    "Release is " + release.getStatus(), Map.of());
        }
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
     * 学员从作业启动实例（§14 + BE-001 §7.2 不变量 2/4/6）：
     * - 开课必须 OPEN、作业必须 PUBLISHED、到达 availableAt、未过关闭点（lateUntil ?? dueAt）；
     * - 实例是 Attempt 专属：启动幂等边界 = (tenantId, assignmentId, userId, attempt, Idempotency-Key)，
     *   自由练习实例与其他作业的实例绝不复用；
     * - assignment/submission/instance 三行同租户。
     */
    @Transactional
    public SubmissionView startAssignment(UUID assignmentId, String idempotencyKey,
                                          HttpServletRequest request) {
        TenantContext ctx = TenantContext.require();
        AssignmentEntity assignment = loadAssignment(assignmentId, ctx.tenantId());
        // 先鉴权后状态校验：不向非学员泄露作业的发布状态
        requireOfferingRole(assignment.getOfferingId(), ctx.tenantId(), ctx.userId(), Set.of("LEARNER"));
        OfferingEntity offering = loadOffering(assignment.getOfferingId(), ctx.tenantId());
        if (!"OPEN".equals(offering.getStatus())) {
            throw ApiException.conflict("ASSIGNMENT_OFFERING_CLOSED",
                    "Offering is " + offering.getStatus(), Map.of());
        }
        if (!"PUBLISHED".equals(assignment.getStatus())) {
            throw ApiException.conflict("ASSIGNMENT_NOT_PUBLISHED",
                    "Assignment is " + assignment.getStatus(), Map.of());
        }
        // BE-001：开放/截止窗口由服务端时钟判定（§7.2 不变量 4）
        Instant now = Instant.now();
        if (assignment.getAvailableAt() != null && now.isBefore(assignment.getAvailableAt())) {
            throw ApiException.conflict("ASSIGNMENT_NOT_OPEN",
                    "Assignment opens at " + assignment.getAvailableAt(), Map.of());
        }
        Instant closesAt = assignment.getLateUntil() != null ? assignment.getLateUntil() : assignment.getDueAt();
        if (closesAt != null && now.isAfter(closesAt)) {
            throw ApiException.conflict("ASSIGNMENT_CLOSED", "Assignment is past its deadline", Map.of());
        }
        // 首期每学员每作业一条提交（uk(assignment_id, user_id) 兜底幂等）；
        // 并发首启：唯一键冲突时回读并发胜出行可靠复用，而非 500（评审整改）
        SubmissionEntity submission = submissions
                .findByAssignmentIdAndUserId(assignmentId, ctx.userId())
                .orElseGet(() -> createSubmissionConcurrentSafe(ctx.tenantId(), assignmentId, ctx.userId()));
        // BE-001：幂等边界包含 tenantId（上下文）+ assignmentId + userId + attempt + Idempotency-Key
        String key = "asg:" + assignmentId + ":" + ctx.userId() + ":" + submission.getId()
                + (idempotencyKey != null ? ":" + idempotencyKey : "");
        // 评审整改：attemptLimit 传入运行时——仅在真正新建实例时计数并限制（恢复/重放不消耗）
        var view = runtime.startForAttempt(ctx.username(), assignment.getReleaseId(), assignmentId,
                submission.getId(), assignment.getAttemptLimit(), usagePurposeOf(ctx.tenantType()), key);
        TaskInstanceEntity instance = instances.findById(view.instanceId())
                .orElseThrow(() -> ApiException.notFound("TASK_STATE_NOT_FOUND", "Instance missing"));
        // §14 防御校验：三行同租户
        if (!ctx.tenantId().equals(instance.getTenantId())) {
            throw new IllegalStateException("instance tenant mismatch: " + instance.getTenantId());
        }
        // BE-001 防御：实例必须是本 Attempt 专属（startForAttempt 已在创建时绑定，此处兜底断言）
        if (!assignmentId.equals(instance.getAssignmentId()) || !submission.getId().equals(instance.getSubmissionId())) {
            throw new IllegalStateException("instance not dedicated to attempt: " + instance.getId());
        }
        UUID boundInstanceId = submission.getTaskInstanceId();
        if (boundInstanceId != null && !boundInstanceId.equals(instance.getId())) {
            // 评审整改：旧实例已回收才会走到新建（活跃实例会被 startForAttempt 恢复返回），
            // 本次启动已消耗一次 Attempt（attemptLimit 在 startForAttempt 内执行）——显式换绑 + 审计
            TaskInstanceEntity previous = instances.findById(boundInstanceId).orElse(null);
            if (previous != null && TaskRuntimeService.isActiveStatus(previous.getStatus())) {
                throw new IllegalStateException(
                        "previous attempt instance still active: " + boundInstanceId);
            }
            submission.rebindInstance(instance.getId());
            audit.record("SUBMISSION_ATTEMPT_REBIND", "submission", submission.getId().toString(),
                    "instance=" + boundInstanceId, "instance=" + instance.getId(), null, request);
        } else {
            submission.attachInstance(instance.getId());
        }
        submissions.save(submission);
        audit.record("SUBMISSION_START", "submission", submission.getId().toString(),
                null, "assignment=" + assignmentId + " instance=" + instance.getId(), null, request);
        return toView(submission, null);
    }

    /**
     * 并发首次启动安全创建（评审整改）：唯一键 uk(assignment_id, user_id) 冲突说明
     * 并发事务已先行提交同一 Submission——在独立事务（REQUIRES_NEW）中插入，冲突仅回滚
     * 内层事务，此处回读胜出行复用（READ_COMMITTED 下立即可见），把竞态从 500 变为可靠恢复。
     */
    private SubmissionEntity createSubmissionConcurrentSafe(UUID tenantId, UUID assignmentId, UUID userId) {
        try {
            return submissionCreator.createFresh(tenantId, assignmentId, userId);
        } catch (DataIntegrityViolationException concurrent) {
            return submissions.findByAssignmentIdAndUserId(assignmentId, userId)
                    .orElseThrow(() -> concurrent);
        }
    }

    /**
     * 正式提交（BE-001 §7.2 不变量 3/4）：
     * - 默认要求关联实例 COMPLETED（submitPolicy=ALLOW_INCOMPLETE 为显式例外）；
     * - 截止/迟交/关闭由服务端时钟判定：dueAt 前正常提交；dueAt～lateUntil 之间标记 late；
     *   超过关闭点或开课 CLOSED / 作业 CLOSED 一律拒绝；
     * - 自由练习实例永远不能绑定正式 Submission（实例必须带有指向本提交的 Attempt 绑定）。
     */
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
        AssignmentEntity assignment = loadAssignment(submission.getAssignmentId(), ctx.tenantId());
        OfferingEntity offering = loadOffering(assignment.getOfferingId(), ctx.tenantId());
        if (!"OPEN".equals(offering.getStatus())) {
            throw ApiException.conflict("SUBMISSION_OFFERING_CLOSED",
                    "Offering is " + offering.getStatus(), Map.of());
        }
        if ("CLOSED".equals(assignment.getStatus())) {
            throw ApiException.conflict("SUBMISSION_CLOSED", "Assignment is CLOSED", Map.of());
        }
        Instant now = Instant.now();
        boolean late = false;
        if (assignment.getDueAt() != null && now.isAfter(assignment.getDueAt())) {
            if (assignment.getLateUntil() != null && !now.isAfter(assignment.getLateUntil())) {
                late = true;
            } else {
                throw ApiException.conflict("SUBMISSION_CLOSED",
                        "Past deadline" + (assignment.getLateUntil() == null ? "" : " (late window ended)"),
                        Map.of());
            }
        }
        // 完成门禁：默认仅 COMPLETED 实例可正式提交
        if (!"ALLOW_INCOMPLETE".equals(assignment.getSubmitPolicy())) {
            TaskInstanceEntity instance = submission.getTaskInstanceId() == null ? null
                    : instances.findById(submission.getTaskInstanceId()).orElse(null);
            if (instance == null || !"COMPLETED".equals(instance.getStatus())) {
                throw new ApiException("SUBMISSION_GATE_NOT_MET", HttpStatus.CONFLICT,
                        "实验尚未完成，不能提交",
                        Map.of("blockingChecks", List.of("TASK_COMPLETED"),
                                "retryable", false, "recoveryAction", "RETURN_TO_LAB"));
            }
            // BE-001：实例必须绑定本 Attempt（防自由练习实例被挂上正式提交）
            if (!submissionId.equals(instance.getSubmissionId())) {
                throw new IllegalStateException("instance " + instance.getId()
                        + " not bound to submission " + submissionId);
            }
        }
        submission.submit(late);
        submissions.save(submission);
        audit.record("SUBMISSION_SUBMIT", "submission", submissionId.toString(),
                "IN_PROGRESS", late ? "SUBMITTED(late)" : "SUBMITTED", null, request);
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
        permissions.requireAnyCapability("REPORT_GRADING");
        if ("IN_PROGRESS".equals(submission.getStatus())) {
            throw ApiException.conflict("SUBMISSION_STATE_CONFLICT",
                    "Submission not yet submitted", Map.of());
        }
        // BE-001：BigDecimal 精确比较——100.01/100 必须被拒绝（旧的 intValue() 截断会放行）
        if (score == null || score.signum() < 0
                || score.compareTo(BigDecimal.valueOf(assignment.getMaxScore())) > 0) {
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

    /** requireStaffOrManage 的布尔版（用于“学员视图过滤 DRAFT”这类不抛错的分支）。 */
    private boolean isStaffOrManage(UUID offeringId, UUID tenantId, UUID userId) {
        TenantContext ctx = TenantContext.require();
        if (permissions.has(PermissionService.COURSE_MANAGE) || ctx.isPlatformAdmin()) {
            return true;
        }
        return offeringMembers.findByTenantIdAndOfferingId(tenantId, offeringId).stream()
                .anyMatch(m -> m.getUserId().equals(userId)
                        && "ACTIVE".equals(m.getStatus()) && STAFF_ROLES.contains(m.getRole()));
    }

    /**
     * BE-001：作业绑定的 release 必须属于当前租户或平台公共作用域（跨租户 UUID 探测按 404 处理）。
     */
    private com.example.devsim.task.infrastructure.TaskReleaseEntity loadReleaseVisible(
            UUID releaseId, UUID tenantId) {
        var release = releases.findById(releaseId)
                .orElseThrow(() -> ApiException.notFound("TASK_DEF_NOT_FOUND",
                        "Release not found: " + releaseId));
        boolean platformScope = com.example.devsim.tenant.application.TenantContext.require()
                .isPlatformAdmin();
        // 平台公共 release 对其他租户只读可见（可绑定）；其他租户的私有 release 不可见
        if (!platformScope && !tenantId.equals(release.getTenantId())
                && !isPlatformRelease(release)) {
            throw ApiException.notFound("TASK_DEF_NOT_FOUND", "Release not found: " + releaseId);
        }
        return release;
    }

    private boolean isPlatformRelease(com.example.devsim.task.infrastructure.TaskReleaseEntity release) {
        // 平台租户的公共任务对所有工作空间可见（与 TaskRuntimeService.assertReleaseVisible 同口径）
        return tenantService.platformTenantId().equals(release.getTenantId());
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
                a.getInstructions(), a.getAvailableAt(), a.getDueAt(), a.getLateUntil(),
                a.getMaxScore(), a.getAttemptLimit(), a.getSubmitPolicy(), a.getStatus());
    }

    private SubmissionView toView(SubmissionEntity s, GradeEntity g) {
        return new SubmissionView(s.getId(), s.getAssignmentId(), s.getUserId(),
                users.findById(s.getUserId()).map(AppUserEntity::getUsername).orElse("?"),
                s.getTaskInstanceId(), s.getStatus(), s.isLate(), s.getSubmittedAt(),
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
                                 String instructions, Instant availableAt, Instant dueAt, Instant lateUntil,
                                 int maxScore, int attemptLimit, String submitPolicy, String status) {
    }

    public record SubmissionView(UUID id, UUID assignmentId, UUID userId, String username,
                                 UUID taskInstanceId, String status, boolean late, Instant submittedAt,
                                 GradeView grade) {
    }

    public record GradeView(BigDecimal score, String comment, Instant gradedAt) {
    }
}
