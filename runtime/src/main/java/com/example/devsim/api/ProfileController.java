package com.example.devsim.api;

import com.example.devsim.tenant.application.ProfileService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * 场景身份档案 API（ADR-003 P3 / 设计文档 §6）：档案创建与组织归属变更。
 * 作用域固定为当前工作空间；PROFILE_MANAGE 写，PROFILE_VIEW 读（PermissionService 权威校验）。
 */
@RestController
@RequestMapping("/api/tenants/current/profiles")
@Profile("!cli")
public class ProfileController {

    private final ProfileService profileService;

    public ProfileController(ProfileService profileService) {
        this.profileService = profileService;
    }

    @GetMapping("/{membershipId}")
    public ApiResponse<ProfileService.ProfileView> ofMembership(@PathVariable UUID membershipId,
                                                                HttpServletRequest request) {
        return ApiResponse.of(profileService.ofMembership(membershipId), request);
    }

    @PostMapping("/employee")
    public ApiResponse<ProfileService.ProfileView> createEmployee(@RequestBody EmployeeProfileRequest body,
                                                                  HttpServletRequest request) {
        return ApiResponse.of(profileService.createEmployee(body.membershipId(), body.no(),
                body.primaryOrgUnitId(), body.position(), body.jobLevel(), request), request);
    }

    @PostMapping("/student")
    public ApiResponse<ProfileService.ProfileView> createStudent(@RequestBody StudentProfileRequest body,
                                                                 HttpServletRequest request) {
        return ApiResponse.of(profileService.createStudent(body.membershipId(), body.no(),
                body.collegeOrgUnitId(), body.majorOrgUnitId(), body.administrativeClassId(),
                body.enrollmentYear(), body.educationLevel(), request), request);
    }

    @PostMapping("/teacher")
    public ApiResponse<ProfileService.ProfileView> createTeacher(@RequestBody TeacherProfileRequest body,
                                                                 HttpServletRequest request) {
        return ApiResponse.of(profileService.createTeacher(body.membershipId(), body.no(),
                body.primaryOrgUnitId(), body.title(), body.employmentType(), request), request);
    }

    /** 转部门/转班：关历史旧窗开新窗，档案只改当前归属。 */
    @PostMapping("/{membershipId}:transfer")
    public ApiResponse<Void> transfer(@PathVariable UUID membershipId,
                                      @RequestBody TransferRequest body,
                                      HttpServletRequest request) {
        profileService.transfer(membershipId, body.orgUnitId(), body.reason(), request);
        return ApiResponse.of(null, request);
    }

    public record EmployeeProfileRequest(UUID membershipId, String no, UUID primaryOrgUnitId,
                                         String position, String jobLevel) {
    }

    public record StudentProfileRequest(UUID membershipId, String no, UUID collegeOrgUnitId,
                                        UUID majorOrgUnitId, UUID administrativeClassId,
                                        Integer enrollmentYear, String educationLevel) {
    }

    public record TeacherProfileRequest(UUID membershipId, String no, UUID primaryOrgUnitId,
                                        String title, String employmentType) {
    }

    public record TransferRequest(UUID orgUnitId, String reason) {
    }
}
