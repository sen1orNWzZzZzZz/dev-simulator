package com.example.devsim.api;

import com.example.devsim.learning.application.TeachingService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * 教学内核 API（ADR-003 P4 / 设计文档 §7）：课程/开课/成员/作业/提交/成绩。
 * 作用域固定为当前工作空间（TenantContext.requireTenantId）；资源级角色在
 * offering_member 上判定，COURSE_MANAGE（租户管理员）可管理全部开课。
 */
@RestController
@RequestMapping("/api/learning")
@Profile("!cli")
public class TeachingController {

    private final TeachingService teaching;

    public TeachingController(TeachingService teaching) {
        this.teaching = teaching;
    }

    // ---------- 课程/项目 ----------

    @GetMapping("/programs")
    public ApiResponse<List<TeachingService.ProgramView>> programs(HttpServletRequest request) {
        return ApiResponse.of(teaching.listPrograms(), request);
    }

    @PostMapping("/programs")
    public ApiResponse<TeachingService.ProgramView> createProgram(@RequestBody ProgramRequest body,
                                                                  HttpServletRequest request) {
        return ApiResponse.of(teaching.createProgram(body.code(), body.name(), body.description(),
                request), request);
    }

    // ---------- 开课/批次 ----------

    @GetMapping("/programs/{programId}/offerings")
    public ApiResponse<List<TeachingService.OfferingView>> offerings(@PathVariable UUID programId,
                                                                     HttpServletRequest request) {
        return ApiResponse.of(teaching.listOfferings(programId), request);
    }

    @PostMapping("/programs/{programId}/offerings")
    public ApiResponse<TeachingService.OfferingView> createOffering(@PathVariable UUID programId,
                                                                    @RequestBody OfferingRequest body,
                                                                    HttpServletRequest request) {
        return ApiResponse.of(teaching.createOffering(programId, body.code(), body.name(),
                body.startsOn(), body.endsOn(), request), request);
    }

    @GetMapping("/offerings/{offeringId}/members")
    public ApiResponse<List<TeachingService.OfferingMemberView>> offeringMembers(
            @PathVariable UUID offeringId, HttpServletRequest request) {
        return ApiResponse.of(teaching.listOfferingMembers(offeringId), request);
    }

    @PostMapping("/offerings/{offeringId}/members")
    public ApiResponse<TeachingService.OfferingMemberView> addOfferingMember(
            @PathVariable UUID offeringId, @RequestBody OfferingMemberRequest body,
            HttpServletRequest request) {
        return ApiResponse.of(teaching.addOfferingMember(offeringId, body.username(), body.role(),
                request), request);
    }

    // ---------- 作业 ----------

    @GetMapping("/offerings/{offeringId}/assignments")
    public ApiResponse<List<TeachingService.AssignmentView>> assignments(@PathVariable UUID offeringId,
                                                                         HttpServletRequest request) {
        return ApiResponse.of(teaching.listAssignments(offeringId), request);
    }

    @PostMapping("/offerings/{offeringId}/assignments")
    public ApiResponse<TeachingService.AssignmentView> createAssignment(
            @PathVariable UUID offeringId, @RequestBody @jakarta.validation.Valid AssignmentRequest body,
            HttpServletRequest request) {
        return ApiResponse.of(teaching.createAssignment(offeringId, body.title(), body.releaseId(),
                body.instructions(), body.availableAt(), body.dueAt(), body.lateUntil(),
                body.maxScore(), body.attemptLimit(), body.submitPolicy(), request), request);
    }

    @PostMapping("/assignments/{assignmentId}:publish")
    public ApiResponse<TeachingService.AssignmentView> publish(@PathVariable UUID assignmentId,
                                                               HttpServletRequest request) {
        return ApiResponse.of(teaching.publishAssignment(assignmentId, request), request);
    }

    /** 学员视角：我所在开课的 PUBLISHED 作业。 */
    @GetMapping("/assignments:mine")
    public ApiResponse<List<TeachingService.AssignmentView>> myAssignments(HttpServletRequest request) {
        return ApiResponse.of(teaching.myAssignments(), request);
    }

    // ---------- 提交与成绩 ----------

    /** 学员从作业启动实验实例（幂等：返回既有提交与实例）。 */
    @PostMapping("/assignments/{assignmentId}:start")
    public ApiResponse<TeachingService.SubmissionView> startAssignment(
            @PathVariable UUID assignmentId,
            @RequestParam(value = "idempotencyKey", required = false) String idempotencyKey,
            HttpServletRequest request) {
        return ApiResponse.of(teaching.startAssignment(assignmentId, idempotencyKey, request), request);
    }

    @PostMapping("/submissions/{submissionId}:submit")
    public ApiResponse<TeachingService.SubmissionView> submit(@PathVariable UUID submissionId,
                                                              HttpServletRequest request) {
        return ApiResponse.of(teaching.submit(submissionId, request), request);
    }

    /** 学员视角：我的全部提交（含成绩）。 */
    @GetMapping("/submissions:mine")
    public ApiResponse<List<TeachingService.SubmissionView>> mySubmissions(HttpServletRequest request) {
        return ApiResponse.of(teaching.mySubmissions(), request);
    }

    @GetMapping("/assignments/{assignmentId}/submissions")
    public ApiResponse<List<TeachingService.SubmissionView>> submissions(@PathVariable UUID assignmentId,
                                                                         HttpServletRequest request) {
        return ApiResponse.of(teaching.submissionsOf(assignmentId), request);
    }

    /** 评分/改分（§15：首次 GRADE_PUBLISH，修改 GRADE_MODIFY）。 */
    @PostMapping("/submissions/{submissionId}/grade")
    public ApiResponse<TeachingService.SubmissionView> grade(@PathVariable UUID submissionId,
                                                             @RequestBody GradeRequest body,
                                                             HttpServletRequest request) {
        return ApiResponse.of(teaching.grade(submissionId, body.score(), body.comment(), request),
                request);
    }

    public record ProgramRequest(String code, String name, String description) {
    }

    public record OfferingRequest(String code, String name, LocalDate startsOn, LocalDate endsOn) {
    }

    public record OfferingMemberRequest(String username, String role) {
    }

    public record AssignmentRequest(
            @jakarta.validation.constraints.NotBlank String title,
            @jakarta.validation.constraints.NotNull UUID releaseId,
            @jakarta.validation.constraints.Size(max = 4096) String instructions,
            Instant availableAt, Instant dueAt, Instant lateUntil,
            @jakarta.validation.constraints.Positive Integer maxScore,
            @jakarta.validation.constraints.Positive Integer attemptLimit,
            @jakarta.validation.constraints.Pattern(regexp = "REQUIRE_COMPLETED|ALLOW_INCOMPLETE")
            String submitPolicy) {
    }

    public record GradeRequest(BigDecimal score, String comment) {
    }
}
