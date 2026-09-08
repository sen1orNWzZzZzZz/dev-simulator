package com.example.devsim.tenant.application;

import com.example.devsim.api.RequestIdFilter;
import com.example.devsim.tenant.infrastructure.AuditLogEntity;
import com.example.devsim.tenant.infrastructure.AuditLogRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * 管理操作审计（ADR-003 / 设计文档 §15）：append-only。actor/tenant 取自 TenantContext；
 * before/after 只存摘要（敏感字段——密码 hash、邮箱正文等——不得写入，§15 末尾）。
 */
@Service
@Profile("!cli")
public class AuditService {

    private static final int MAX_SUMMARY = 1024;

    private final AuditLogRepository auditLog;

    public AuditService(AuditLogRepository auditLog) {
        this.auditLog = auditLog;
    }

    public void record(String action, String resourceType, String resourceId,
                       String beforeSummary, String afterSummary, String reason,
                       HttpServletRequest request) {
        TenantContext ctx = TenantContext.current();
        auditLog.save(new AuditLogEntity(UUID.randomUUID(),
                ctx == null ? null : ctx.userId(),
                ctx == null ? null : ctx.membershipId(),
                ctx == null ? null : ctx.tenantId(),
                action, resourceType, resourceId,
                truncate(beforeSummary), truncate(afterSummary), truncate(reason),
                request == null ? null : RequestIdFilter.current(request),
                request == null ? null : clientIp(request)));
    }

    public void record(String action, String resourceType, String resourceId,
                       String beforeSummary, String afterSummary) {
        record(action, resourceType, resourceId, beforeSummary, afterSummary, null, null);
    }

    private static String truncate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() <= MAX_SUMMARY ? s : s.substring(0, MAX_SUMMARY);
    }

    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
