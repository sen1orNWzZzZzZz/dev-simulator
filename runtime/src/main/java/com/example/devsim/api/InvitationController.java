package com.example.devsim.api;

import com.example.devsim.tenant.application.MemberLifecycleService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 我的邀请（ADR-003 P3）：用户视角的邀请列表与接受。
 * 邀请本身由管理员在当前工作空间发起（TenantController:invite），令牌带外交付（§19-10）。
 */
@RestController
@RequestMapping("/api/me/invitations")
@Profile("!cli")
public class InvitationController {

    private final MemberLifecycleService lifecycle;

    public InvitationController(MemberLifecycleService lifecycle) {
        this.lifecycle = lifecycle;
    }

    @GetMapping
    public ApiResponse<List<MemberLifecycleService.InvitationView>> list(HttpServletRequest request) {
        return ApiResponse.of(lifecycle.myInvitations(), request);
    }

    @PostMapping("/{token}/accept")
    public ApiResponse<Void> accept(@PathVariable String token, HttpServletRequest request) {
        lifecycle.acceptInvitation(token, request);
        return ApiResponse.of(null, request);
    }
}
