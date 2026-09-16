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
import com.example.devsim.tenant.infrastructure.MembershipEntity;
import com.example.devsim.tenant.infrastructure.MembershipRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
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
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 教学内核（ADR-003 P4 / 设计文档 §7、§14）：课程/开课/成员/作业/提交/成绩。
 * 核心断言：资源级角色判定、§14 同租户绑定、提交/评分状态机、改分审计。
 */
class TeachingServiceTest {

    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-00000000f001");
    private static final UUID OTHER_TENANT = UUID.fromString("00000000-0000-0000-0000-00000000f002");
    private static final UUID ADMIN_ID = UUID.fromString("00000000-0000-0000-0000-00000000f010");
    private static final UUID TEACHER_ID = UUID.fromString("00000000-0000-0000-0000-00000000f011");
    private static final UUID STUDENT_ID = UUID.fromString("00000000-0000-0000-0000-00000000f012");
    private static final UUID RELEASE_ID = UUID.fromString("00000000-0000-0000-0000-00000000f020");

    private final LearningProgramRepository programs = mock(LearningProgramRepository.class);
    private final OfferingRepository offerings = mock(OfferingRepository.class);
    private final OfferingMemberRepository offeringMembers = mock(OfferingMemberRepository.class);
    private final AssignmentRepository assignments = mock(AssignmentRepository.class);
    private final SubmissionRepository submissions = mock(SubmissionRepository.class);
    private final GradeRepository grades = mock(GradeRepository.class);
    private final AppUserRepository users = mock(AppUserRepository.class);
    private final MembershipRepository memberships = mock(MembershipRepository.class);
    private final TaskRuntimeService runtime = mock(TaskRuntimeService.class);
    private final TaskInstanceRepository instances = mock(TaskInstanceRepository.class);
    private final com.example.devsim.task.infrastructure.TaskReleaseRepository releases =
            mock(com.example.devsim.task.infrastructure.TaskReleaseRepository.class);
    private final com.example.devsim.tenant.application.TenantService tenantService =
            mock(com.example.devsim.tenant.application.TenantService.class);
    private final AuditService audit = mock(AuditService.class);

    private final TeachingService service = new TeachingService(programs, offerings, offeringMembers,
            assignments, submissions, new SubmissionCreator(submissions), grades,
            users, memberships, runtime, instances, releases,
            new PermissionService(), audit, tenantService);

    private final Map<UUID, OfferingMemberEntity> memberStore = new HashMap<>();
    private final Map<UUID, SubmissionEntity> submissionStore = new HashMap<>();
    private final Map<UUID, TaskInstanceEntity> instanceStore = new HashMap<>();

    private OfferingEntity offering;
    private AssignmentEntity assignment;

    @BeforeEach
    void setUp() {
        setContext(ADMIN_ID, "admin", Set.of(PermissionService.COURSE_MANAGE));
        offering = new OfferingEntity(UUID.randomUUID(), TENANT, UUID.randomUUID(),
                "2026-spring-01", "2026春季-1班", null, null);
        assignment = new AssignmentEntity(UUID.randomUUID(), TENANT, offering.getId(),
                "实验一：Redis 安装", RELEASE_ID, null, null, 100, ADMIN_ID);
        when(offerings.findById(offering.getId())).thenReturn(Optional.of(offering));
        when(assignments.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        // BE-001：release 可见性/PUBLISHED 校验的默认桩——本租户 PUBLISHED release
        var release = new com.example.devsim.task.infrastructure.TaskReleaseEntity(
                RELEASE_ID, TENANT, UUID.randomUUID(), "1.0.0", "simulator.dev/v1alpha1", "d", "{}");
        release.setStatus("PUBLISHED");
        when(releases.findById(RELEASE_ID)).thenReturn(Optional.of(release));
        when(tenantService.platformTenantId())
                .thenReturn(UUID.fromString("00000000-0000-0000-0000-000000000099"));
        when(assignments.findByTenantIdAndOfferingIdOrderByCreatedAtDesc(any(), any()))
                .thenAnswer(inv -> List.of(assignment));
        when(offeringMembers.save(any())).thenAnswer(inv -> {
            OfferingMemberEntity m = inv.getArgument(0);
            memberStore.put(m.getId(), m);
            return m;
        });
        when(offeringMembers.findByTenantIdAndOfferingId(any(), any())).thenAnswer(inv ->
                memberStore.values().stream()
                        .filter(m -> m.getTenantId().equals(inv.getArgument(0))
                                && m.getOfferingId().equals(inv.getArgument(1)))
                        .toList());
        when(offeringMembers.findByTenantIdAndUserIdAndStatus(any(), any(), any())).thenAnswer(inv ->
                memberStore.values().stream()
                        .filter(m -> m.getTenantId().equals(inv.getArgument(0))
                                && m.getUserId().equals(inv.getArgument(1))
                                && m.getStatus().equals(inv.getArgument(2)))
                        .toList());
        when(submissions.save(any())).thenAnswer(inv -> {
            SubmissionEntity s = inv.getArgument(0);
            submissionStore.put(s.getId(), s);
            return s;
        });
        // SubmissionCreator.createFresh 走 saveAndFlush（并发安全的独立事务插入）
        when(submissions.saveAndFlush(any())).thenAnswer(inv -> {
            SubmissionEntity s = inv.getArgument(0);
            submissionStore.put(s.getId(), s);
            return s;
        });
        when(submissions.findById(any())).thenAnswer(inv ->
                Optional.ofNullable(submissionStore.get(inv.getArgument(0))));
        when(submissions.findByAssignmentIdAndUserId(any(), any())).thenAnswer(inv ->
                submissionStore.values().stream()
                        .filter(s -> s.getAssignmentId().equals(inv.getArgument(0))
                                && s.getUserId().equals(inv.getArgument(1)))
                        .findFirst());
        when(users.findById(any())).thenAnswer(inv ->
                Optional.of(new AppUserEntity(inv.getArgument(0), "u", "h", "STUDENT", "U")));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    // ---------- 开课成员 ----------

    @Test
    void addMemberRequiresActiveTenantMembership() {
        AppUserEntity stu = new AppUserEntity(STUDENT_ID, "student-1", "h", "STUDENT", "学生一");
        when(users.findByUsername("student-1")).thenReturn(Optional.of(stu));
        when(memberships.findByTenantIdAndUserId(TENANT, STUDENT_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.addOfferingMember(offering.getId(), "student-1", "LEARNER", null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("NOT_TENANT_MEMBER"));
    }

    // ---------- 作业启动（§14 同租户绑定） ----------

    @Test
    void startAssignmentBindsTeachingContext() {
        assignment.publish();
        addLearner();
        setContext(STUDENT_ID, "student-1", Set.of("TASK_LAUNCH"));
        UUID instanceId = UUID.randomUUID();
        TaskInstanceEntity instance = new TaskInstanceEntity(instanceId, TENANT, "student-1",
                RELEASE_ID, "RUNNING", null);
        instanceStore.put(instanceId, instance);
        when(instances.findById(instanceId)).thenReturn(Optional.of(instance));
        // BE-001：教学上下文在 startForAttempt 创建时原子绑定（mock 模拟真实行为）
        when(runtime.startForAttempt(any(), any(), any(), any(), anyInt(), any(), any()))
                .thenAnswer(inv -> {
            instance.attachTeachingContext(inv.getArgument(5), inv.getArgument(2), inv.getArgument(3));
            return new TaskRuntimeService.TaskInstanceView(
                    instanceId, "student-1", RELEASE_ID, "redis", "Redis", "1.0.0",
                    "RUNNING", "RUNNING", null, null, null, List.of());
        });
        when(instances.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var view = service.startAssignment(assignment.getId(), null, null);

        assertThat(view.status()).isEqualTo("IN_PROGRESS");
        assertThat(view.taskInstanceId()).isEqualTo(instanceId);
        // §14：实例绑定教学上下文且同租户
        assertThat(instance.getUsagePurpose()).isEqualTo("COURSE_ASSIGNMENT");
        assertThat(instance.getAssignmentId()).isEqualTo(assignment.getId());
        assertThat(instance.getSubmissionId()).isEqualTo(view.id());
        assertThat(submissionStore.get(view.id()).getTenantId()).isEqualTo(TENANT);
        // 幂等：再次启动复用同一提交
        var again = service.startAssignment(assignment.getId(), null, null);
        assertThat(again.id()).isEqualTo(view.id());
    }

    @Test
    void startAssignmentRequiresLearnerAndPublished() {
        setContext(STUDENT_ID, "student-1", Set.of("TASK_LAUNCH"));
        // 非学员
        assertThatThrownBy(() -> service.startAssignment(assignment.getId(), null, null))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(e.code()).isEqualTo("OFFERING_ACCESS_DENIED");
                });
        // 学员但作业未发布
        addLearner();
        assertThatThrownBy(() -> service.startAssignment(assignment.getId(), null, null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("ASSIGNMENT_NOT_PUBLISHED"));
    }

    @Test
    void startAssignmentPassesAttemptLimitToRuntime() {
        assignment.publish();
        addLearner();
        setContext(STUDENT_ID, "student-1", Set.of("TASK_LAUNCH"));
        stubAttemptInstance(UUID.randomUUID());

        service.startAssignment(assignment.getId(), null, null);

        // 评审整改：作业的 attempt_limit 必须透传到运行时做 Attempt 计数限制（默认 1）
        verify(runtime).startForAttempt(any(), any(), any(), any(),
                eq(assignment.getAttemptLimit()), any(), any());
    }

    @Test
    void concurrentFirstStartRecoversExistingSubmission() {
        assignment.publish();
        addLearner();
        setContext(STUDENT_ID, "student-1", Set.of("TASK_LAUNCH"));
        // 并发场景：首次查找未命中 → createFresh 撞唯一键（并发事务已提交）→ 回读到胜出行
        // 注意用 doReturn/doThrow 覆盖 setUp 的 thenAnswer 桩（when() 形式会先执行旧 Answer）
        SubmissionEntity winner = new SubmissionEntity(UUID.randomUUID(), TENANT,
                assignment.getId(), STUDENT_ID);
        doReturn(Optional.empty(), Optional.of(winner))
                .when(submissions).findByAssignmentIdAndUserId(assignment.getId(), STUDENT_ID);
        doThrow(new DataIntegrityViolationException("duplicate key: uk(assignment_id, user_id)"))
                .when(submissions).saveAndFlush(any());
        stubAttemptInstance(UUID.randomUUID());

        var view = service.startAssignment(assignment.getId(), null, null);

        // 可靠复用并发胜出的 Submission，而非 500
        assertThat(view.id()).isEqualTo(winner.getId());
    }

    @Test
    void rebindAfterPreviousInstanceRecycledIsAudited() {
        assignment.publish();
        addLearner();
        setContext(STUDENT_ID, "student-1", Set.of("TASK_LAUNCH"));
        // 既有提交绑定的实例已被回收（EXPIRED 非活跃）→ 新 Attempt 显式换绑
        SubmissionEntity submission = new SubmissionEntity(UUID.randomUUID(), TENANT,
                assignment.getId(), STUDENT_ID);
        UUID oldInstanceId = UUID.randomUUID();
        TaskInstanceEntity old = new TaskInstanceEntity(oldInstanceId, TENANT, "student-1",
                RELEASE_ID, "EXPIRED", null);
        submission.attachInstance(oldInstanceId);
        submissionStore.put(submission.getId(), submission);
        when(instances.findById(oldInstanceId)).thenReturn(Optional.of(old));
        UUID newInstanceId = stubAttemptInstance(UUID.randomUUID());

        var view = service.startAssignment(assignment.getId(), null, null);

        assertThat(view.taskInstanceId()).isEqualTo(newInstanceId);
        assertThat(submission.getTaskInstanceId()).isEqualTo(newInstanceId);
        verify(audit).record(eq("SUBMISSION_ATTEMPT_REBIND"), eq("submission"),
                eq(submission.getId().toString()), any(), any(), any(), any());
    }

    @Test
    void attachInstanceRefusesSilentOverwrite() {
        SubmissionEntity s = new SubmissionEntity(UUID.randomUUID(), TENANT,
                assignment.getId(), STUDENT_ID);
        UUID first = UUID.randomUUID();
        s.attachInstance(first);
        s.attachInstance(first); // 幂等重绑同一实例：放行
        assertThatThrownBy(() -> s.attachInstance(UUID.randomUUID()))
                .isInstanceOf(IllegalStateException.class);
        // 显式换绑走 rebindInstance（服务层负责前置校验与审计）
        UUID second = UUID.randomUUID();
        s.rebindInstance(second);
        assertThat(s.getTaskInstanceId()).isEqualTo(second);
    }

    /** mock startForAttempt 返回并登记一个已绑定教学上下文的 RUNNING 实例。 */
    private UUID stubAttemptInstance(UUID instanceId) {
        TaskInstanceEntity instance = new TaskInstanceEntity(instanceId, TENANT, "student-1",
                RELEASE_ID, "RUNNING", null);
        instanceStore.put(instanceId, instance);
        when(instances.findById(instanceId)).thenReturn(Optional.of(instance));
        when(runtime.startForAttempt(any(), any(), any(), any(), anyInt(), any(), any()))
                .thenAnswer(inv -> {
            instance.attachTeachingContext(inv.getArgument(5), inv.getArgument(2), inv.getArgument(3));
            return new TaskRuntimeService.TaskInstanceView(
                    instanceId, "student-1", RELEASE_ID, "redis", "Redis", "1.0.0",
                    "RUNNING", "RUNNING", null, null, null, List.of());
        });
        return instanceId;
    }

    // ---------- 提交与成绩 ----------

    @Test
    void gradeFlowPublishesThenAuditsModify() {
        SubmissionEntity submission = new SubmissionEntity(UUID.randomUUID(), TENANT,
                assignment.getId(), STUDENT_ID);
        submission.submit(false);
        submissionStore.put(submission.getId(), submission);
        List<GradeEntity> gradeStore = new ArrayList<>();
        when(grades.save(any())).thenAnswer(inv -> {
            GradeEntity g = inv.getArgument(0);
            gradeStore.removeIf(x -> x.getId().equals(g.getId()));
            gradeStore.add(g);
            return g;
        });
        when(grades.findBySubmissionId(submission.getId())).thenAnswer(inv ->
                gradeStore.stream().filter(g -> g.getSubmissionId().equals(submission.getId()))
                        .findFirst());

        var graded = service.grade(submission.getId(), new BigDecimal("85.5"), "不错", null);
        assertThat(graded.status()).isEqualTo("GRADED");
        assertThat(graded.grade().score()).isEqualByComparingTo("85.5");
        verify(audit).record(org.mockito.ArgumentMatchers.eq("GRADE_PUBLISH"), any(), any(),
                any(), any(), any(), any());

        // 修改已发布成绩（§15 审计 GRADE_MODIFY）
        service.grade(submission.getId(), new BigDecimal("90"), "复核上调", null);
        verify(audit).record(org.mockito.ArgumentMatchers.eq("GRADE_MODIFY"), any(), any(),
                org.mockito.ArgumentMatchers.eq("score=85.5"),
                org.mockito.ArgumentMatchers.eq("score=90"), any(), any());
    }

    @Test
    void gradeRejectsUnsubmittedAndOutOfRange() {
        SubmissionEntity submission = new SubmissionEntity(UUID.randomUUID(), TENANT,
                assignment.getId(), STUDENT_ID);
        submissionStore.put(submission.getId(), submission);

        assertThatThrownBy(() -> service.grade(submission.getId(), new BigDecimal("80"), null, null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("SUBMISSION_STATE_CONFLICT"));

        submission.submit(false);
        assertThatThrownBy(() -> service.grade(submission.getId(), new BigDecimal("101"), null, null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("GRADE_SCORE_INVALID"));
    }

    /** BE-001：BigDecimal 精确比较——100.01/100 必须被拒绝（旧 intValue() 截断会放行）。 */
    @Test
    void gradeRejectsFractionalOverflow() {
        SubmissionEntity submission = new SubmissionEntity(UUID.randomUUID(), TENANT,
                assignment.getId(), STUDENT_ID);
        submission.submit(false);
        submissionStore.put(submission.getId(), submission);

        assertThatThrownBy(() -> service.grade(submission.getId(), new BigDecimal("100.01"), null, null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("GRADE_SCORE_INVALID"));
        assertThatThrownBy(() -> service.grade(submission.getId(), new BigDecimal("100.99"), null, null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("GRADE_SCORE_INVALID"));
        // 边界值 100.00 合法
        List<GradeEntity> gradeStore = new ArrayList<>();
        when(grades.save(any())).thenAnswer(inv -> {
            GradeEntity g = inv.getArgument(0);
            gradeStore.add(g);
            return g;
        });
        when(grades.findBySubmissionId(submission.getId())).thenAnswer(inv ->
                gradeStore.stream().findFirst());
        assertThat(service.grade(submission.getId(), new BigDecimal("100.00"), null, null).grade().score())
                .isEqualByComparingTo("100.00");
    }

    @Test
    void submitOnlyByOwner() {
        SubmissionEntity submission = new SubmissionEntity(UUID.randomUUID(), TENANT,
                assignment.getId(), STUDENT_ID);
        submissionStore.put(submission.getId(), submission);
        setContext(TEACHER_ID, "teacher-1", Set.of());

        assertThatThrownBy(() -> service.submit(submission.getId(), null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("SUBMISSION_NOT_YOURS"));
    }

    // ---------- BE-001 提交门禁 ----------

    /** 组装一条 IN_PROGRESS 提交，实例状态可指定；实例已绑定该 Attempt。 */
    private SubmissionEntity inProgressSubmission(AssignmentEntity asg, String instanceStatus) {
        SubmissionEntity submission = new SubmissionEntity(UUID.randomUUID(), TENANT,
                asg.getId(), STUDENT_ID);
        TaskInstanceEntity instance = new TaskInstanceEntity(UUID.randomUUID(), TENANT, "student-1",
                RELEASE_ID, instanceStatus, null);
        instance.attachTeachingContext("COURSE_ASSIGNMENT", asg.getId(), submission.getId());
        submission.attachInstance(instance.getId());
        submissionStore.put(submission.getId(), submission);
        instanceStore.put(instance.getId(), instance);
        when(instances.findById(instance.getId())).thenReturn(Optional.of(instance));
        return submission;
    }

    @Test
    void submitRequiresCompletedInstanceByDefault() {
        setContext(STUDENT_ID, "student-1", Set.of("TASK_LAUNCH"));
        SubmissionEntity running = inProgressSubmission(assignment, "RUNNING");
        assertThatThrownBy(() -> service.submit(running.getId(), null))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.code()).isEqualTo("SUBMISSION_GATE_NOT_MET");
                    assertThat(e.details().get("blockingChecks")).isEqualTo(List.of("TASK_COMPLETED"));
                    assertThat(e.details().get("recoveryAction")).isEqualTo("RETURN_TO_LAB");
                });

        // 完成后可提交
        instanceStore.values().forEach(i -> i.transitionTo("COMPLETED"));
        var view = service.submit(running.getId(), null);
        assertThat(view.status()).isEqualTo("SUBMITTED");
        assertThat(view.late()).isFalse();
    }

    @Test
    void submitWithoutInstanceRejected() {
        setContext(STUDENT_ID, "student-1", Set.of("TASK_LAUNCH"));
        SubmissionEntity submission = new SubmissionEntity(UUID.randomUUID(), TENANT,
                assignment.getId(), STUDENT_ID);
        submissionStore.put(submission.getId(), submission);
        assertThatThrownBy(() -> service.submit(submission.getId(), null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("SUBMISSION_GATE_NOT_MET"));
    }

    @Test
    void submitAfterDeadlineRejectedAndLateWindowMarked() {
        setContext(STUDENT_ID, "student-1", Set.of("TASK_LAUNCH"));
        java.time.Instant now = java.time.Instant.now();
        // 无迟交窗口：dueAt 过后一律拒绝
        AssignmentEntity strict = new AssignmentEntity(UUID.randomUUID(), TENANT, offering.getId(),
                "严格截止", RELEASE_ID, null, null, now.minusSeconds(3600), null, 100, null, null, ADMIN_ID);
        when(assignments.findById(strict.getId())).thenReturn(Optional.of(strict));
        SubmissionEntity s1 = inProgressSubmission(strict, "COMPLETED");
        assertThatThrownBy(() -> service.submit(s1.getId(), null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("SUBMISSION_CLOSED"));

        // 有迟交窗口：dueAt 后、lateUntil 前允许但标记 late
        AssignmentEntity lenient = new AssignmentEntity(UUID.randomUUID(), TENANT, offering.getId(),
                "允许迟交", RELEASE_ID, null, null, now.minusSeconds(3600), now.plusSeconds(3600),
                100, null, null, ADMIN_ID);
        when(assignments.findById(lenient.getId())).thenReturn(Optional.of(lenient));
        SubmissionEntity s2 = inProgressSubmission(lenient, "COMPLETED");
        var view = service.submit(s2.getId(), null);
        assertThat(view.status()).isEqualTo("SUBMITTED");
        assertThat(view.late()).isTrue();
    }

    @Test
    void closedOfferingCannotSubmit() {
        setContext(STUDENT_ID, "student-1", Set.of("TASK_LAUNCH"));
        SubmissionEntity submission = inProgressSubmission(assignment, "COMPLETED");
        offering.close();
        assertThatThrownBy(() -> service.submit(submission.getId(), null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("SUBMISSION_OFFERING_CLOSED"));
    }

    @Test
    void startAssignmentRejectsNotYetOpenAndClosedWindows() {
        assignment.publish();
        addLearner();
        setContext(STUDENT_ID, "student-1", Set.of("TASK_LAUNCH"));
        java.time.Instant now = java.time.Instant.now();

        // 未到开放时间
        AssignmentEntity future = new AssignmentEntity(UUID.randomUUID(), TENANT, offering.getId(),
                "未开放", RELEASE_ID, null, now.plusSeconds(3600), now.plusSeconds(7200), null,
                100, null, null, ADMIN_ID);
        future.publish();
        when(assignments.findById(future.getId())).thenReturn(Optional.of(future));
        assertThatThrownBy(() -> service.startAssignment(future.getId(), null, null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("ASSIGNMENT_NOT_OPEN"));

        // 已过关闭点（dueAt 且无迟交窗口）
        AssignmentEntity past = new AssignmentEntity(UUID.randomUUID(), TENANT, offering.getId(),
                "已截止", RELEASE_ID, null, null, now.minusSeconds(60), null, 100, null, null, ADMIN_ID);
        past.publish();
        when(assignments.findById(past.getId())).thenReturn(Optional.of(past));
        assertThatThrownBy(() -> service.startAssignment(past.getId(), null, null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("ASSIGNMENT_CLOSED"));

        // 开课 CLOSED 不可启动
        AssignmentEntity other = new AssignmentEntity(UUID.randomUUID(), TENANT, offering.getId(),
                "开课关闭", RELEASE_ID, null, null, 100, ADMIN_ID);
        other.publish();
        when(assignments.findById(other.getId())).thenReturn(Optional.of(other));
        offering.close();
        assertThatThrownBy(() -> service.startAssignment(other.getId(), null, null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("ASSIGNMENT_OFFERING_CLOSED"));
    }

    // ---------- BE-001 / 权限底座：学员不得读取 DRAFT ----------

    @Test
    void learnerCannotSeeDraftAssignments() {
        addLearner();
        setContext(STUDENT_ID, "student-1", Set.of("TASK_LAUNCH"));
        // assignment 仍是 DRAFT → 学员视图应为空
        assertThat(service.listAssignments(offering.getId())).isEmpty();
        // 发布后学员可见
        assignment.publish();
        assertThat(service.listAssignments(offering.getId())).hasSize(1);
        // staff 全量可见（含 DRAFT）
        assignment.close();
        AssignmentEntity draft = new AssignmentEntity(UUID.randomUUID(), TENANT, offering.getId(),
                "草稿", RELEASE_ID, null, null, 100, ADMIN_ID);
        when(assignments.findByTenantIdAndOfferingIdOrderByCreatedAtDesc(any(), any()))
                .thenAnswer(inv -> List.of(assignment, draft));
        setContext(ADMIN_ID, "admin", Set.of(PermissionService.COURSE_MANAGE));
        assertThat(service.listAssignments(offering.getId())).hasSize(2);
    }

    // ---------- 跨租户 ----------

    @Test
    void crossTenantAssignmentNotFound() {
        setContext(ADMIN_ID, "admin", Set.of(PermissionService.COURSE_MANAGE));
        TenantContext.set(new TenantContext(ADMIN_ID, "admin", "STUDENT", OTHER_TENANT, "other",
                "EDUCATION", UUID.randomUUID(), List.of(), Set.of(PermissionService.COURSE_MANAGE),
                Set.of()));

        assertThatThrownBy(() -> service.publishAssignment(assignment.getId(), null))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(e.code()).isEqualTo("ASSIGNMENT_NOT_FOUND");
                });
    }

    // ---------- helpers ----------

    private void addLearner() {
        OfferingMemberEntity learner = new OfferingMemberEntity(UUID.randomUUID(), TENANT,
                offering.getId(), STUDENT_ID, "LEARNER");
        memberStore.put(learner.getId(), learner);
    }

    private static void setContext(UUID userId, String username, Set<String> permissions) {
        TenantContext.set(new TenantContext(userId, username, "STUDENT", TENANT, "school-a",
                "EDUCATION", UUID.randomUUID(), List.of(), permissions,
                Set.of("COURSE_MANAGEMENT", "ASSIGNMENT_MANAGEMENT", "REPORT_GRADING")));
    }
}
