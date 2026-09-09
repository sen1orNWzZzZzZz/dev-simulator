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
    private final AuditService audit = mock(AuditService.class);

    private final TeachingService service = new TeachingService(programs, offerings, offeringMembers,
            assignments, submissions, grades, users, memberships, runtime, instances,
            new PermissionService(), audit);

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
        when(runtime.start(any(), any(), any())).thenReturn(new TaskRuntimeService.TaskInstanceView(
                instanceId, "student-1", RELEASE_ID, "redis", "Redis", "1.0.0",
                "RUNNING", "RUNNING", null, null, null, List.of()));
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

    // ---------- 提交与成绩 ----------

    @Test
    void gradeFlowPublishesThenAuditsModify() {
        SubmissionEntity submission = new SubmissionEntity(UUID.randomUUID(), TENANT,
                assignment.getId(), STUDENT_ID);
        submission.submit();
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

        submission.submit();
        assertThatThrownBy(() -> service.grade(submission.getId(), new BigDecimal("101"), null, null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("GRADE_SCORE_INVALID"));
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
                "EDUCATION", UUID.randomUUID(), List.of(), permissions, Set.of()));
    }
}
