package com.example.devsim.api;

import com.example.devsim.tenant.application.MemberLifecycleService;
import com.example.devsim.tenant.application.TenantAdminService;
import com.example.devsim.tenant.application.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 当前工作空间 API（ADR-003 P4 / 设计文档 §11）：上下文查询 + 租户内成员管理。
 * 成员管理由 PermissionService（MEMBER_MANAGE）鉴权，作用域固定为当前工作空间
 * （TenantAdminService.requireManageable 强制 tenantId == 当前租户）。
 */
@RestController
@RequestMapping("/api/tenants")
@Profile("!cli")
public class TenantController {

    private final TenantAdminService adminService;
    private final MemberLifecycleService lifecycle;

    public TenantController(TenantAdminService adminService, MemberLifecycleService lifecycle) {
        this.adminService = adminService;
        this.lifecycle = lifecycle;
    }

    /** 当前工作空间详情：能力集与我在其中的角色/权限（前端导航据此渲染，§11.1-6）。 */
    @GetMapping("/current")
    public ApiResponse<CurrentTenantView> current(HttpServletRequest request) {
        TenantContext ctx = TenantContext.require();
        return ApiResponse.of(new CurrentTenantView(ctx.tenantId(), ctx.tenantCode(),
                ctx.tenantType(), ctx.roleCodes(), List.copyOf(ctx.permissions()),
                List.copyOf(ctx.capabilities())), request);
    }

    @GetMapping("/current/members")
    public ApiResponse<List<TenantAdminService.MemberView>> members(HttpServletRequest request) {
        return ApiResponse.of(adminService.listMembers(TenantContext.requireTenantId()), request);
    }

    @PostMapping("/current/members")
    public ApiResponse<TenantAdminService.MemberView> addMember(@RequestBody AddMemberRequest body,
                                                                HttpServletRequest request) {
        return ApiResponse.of(adminService.addMember(TenantContext.requireTenantId(),
                body.username(), body.displayName(), body.password(), body.memberType(),
                body.roleCodes(), request), request);
    }

    @PatchMapping("/current/members/{membershipId}")
    public ApiResponse<TenantAdminService.MemberView> updateMember(@PathVariable UUID membershipId,
                                                                   @RequestBody UpdateMemberRequest body,
                                                                   HttpServletRequest request) {
        return ApiResponse.of(adminService.updateMemberStatus(TenantContext.requireTenantId(),
                membershipId, body.status(), request), request);
    }

    // ---------- ADR-003 P3：邀请 / CSV 导入 / 毕业 / 离职 ----------

    /** 邀请已有账号的用户（返回一次性令牌，管理员带外交付，§19-10 首期无邮件通道）。 */
    @PostMapping("/current/members:invite")
    public ApiResponse<MemberLifecycleService.InviteView> invite(@RequestBody InviteRequest body,
                                                                 HttpServletRequest request) {
        return ApiResponse.of(lifecycle.invite(TenantContext.requireTenantId(), body.username(),
                body.memberType(), body.roleCodes(), request), request);
    }

    /** CSV 批量导入（§16.1-4）：逐行独立事务，返回成功/跳过/错误行报告。 */
    @PostMapping("/current/members:import")
    public ApiResponse<MemberLifecycleService.ImportResult> importCsv(@RequestBody ImportRequest body,
                                                                      HttpServletRequest request) {
        return ApiResponse.of(lifecycle.importCsv(TenantContext.requireTenantId(), body.csv(), request),
                request);
    }

    /** 毕业（§12.3）：学生档案 GRADUATED + 成员关系停用，历史保留。 */
    @PostMapping("/current/members/{membershipId}:graduate")
    public ApiResponse<Void> graduate(@PathVariable UUID membershipId,
                                      @RequestBody(required = false) ReasonRequest body,
                                      HttpServletRequest request) {
        lifecycle.graduate(TenantContext.requireTenantId(), membershipId,
                body == null ? null : body.reason(), request);
        return ApiResponse.of(null, request);
    }

    /** 离职（§6.2/§12.3）：员工档案 LEFT + 成员关系停用，历史保留。 */
    @PostMapping("/current/members/{membershipId}:leave")
    public ApiResponse<Void> leave(@PathVariable UUID membershipId,
                                   @RequestBody(required = false) ReasonRequest body,
                                   HttpServletRequest request) {
        lifecycle.leave(TenantContext.requireTenantId(), membershipId,
                body == null ? null : body.reason(), request);
        return ApiResponse.of(null, request);
    }

    public record CurrentTenantView(UUID tenantId, String code, String type,
                                    List<String> roleCodes, List<String> permissions,
                                    List<String> capabilities) {
    }

    public record AddMemberRequest(String username, String displayName, String password,
                                   String memberType, List<String> roleCodes) {
    }

    public record UpdateMemberRequest(String status) {
    }

    public record InviteRequest(String username, String memberType, java.util.List<String> roleCodes) {
    }

    public record ImportRequest(String csv) {
    }

    public record ReasonRequest(String reason) {
    }
}
