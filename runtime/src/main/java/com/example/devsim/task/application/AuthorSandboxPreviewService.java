package com.example.devsim.task.application;

import com.example.devsim.runtime.application.TaskRuntimeService;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.shared.error.TaskValidationException;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.example.devsim.tenant.application.AuditService;
import com.example.devsim.tenant.application.PermissionService;
import com.example.devsim.tenant.application.TenantContext;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
@Profile("!cli")
public class AuthorSandboxPreviewService {
    private final TaskReleaseRepository releases;
    private final ReleaseArtifactStore artifacts;
    private final TaskPackageValidator validator;
    private final TaskRuntimeService runtime;
    private final PermissionService permissions;
    private final AuditService audit;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    public AuthorSandboxPreviewService(TaskReleaseRepository releases,ReleaseArtifactStore artifacts,TaskPackageValidator validator,
                                       TaskRuntimeService runtime,PermissionService permissions,AuditService audit,org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.releases=releases;this.artifacts=artifacts;this.validator=validator;this.runtime=runtime;this.permissions=permissions;this.audit=audit;
        this.jdbc=jdbc;
    }

    @Transactional
    public TaskRuntimeService.TaskInstanceView start(UUID releaseId,UUID commandId) {
        permissions.require(PermissionService.TASK_AUTHOR);
        permissions.requireAnyCapability("TASK_AUTHORING","PERSONAL_LAB");
        var ctx=TenantContext.require();
        jdbc.execute((java.sql.Connection connection) -> {
            try(var statement=connection.prepareStatement("select pg_advisory_xact_lock(hashtextextended(?,0))")) {
                statement.setString(1,"author-preview/"+ctx.tenantId()+"/"+ctx.username());statement.execute();
            }
            return null;
        });
        var release=releases.findById(releaseId).filter(row -> ctx.tenantId().equals(row.getTenantId()))
                .orElseThrow(() -> ApiException.notFound("TASK_DEF_NOT_FOUND","Candidate not found in this workspace"));
        if (!Set.of("DRAFT","TESTED","REJECTED").contains(release.getStatus())) throw ApiException.conflict("PREVIEW_STATUS_INVALID","Preview requires an unpublished candidate",Map.of());
        if(commandId==null) throw ApiException.badRequest("PREVIEW_COMMAND_REQUIRED","A command ID is required");
        var snapshot=artifacts.snapshotPathOf(release);
        if(snapshot==null) throw ApiException.conflict("PREVIEW_ARTIFACT_REQUIRED","Re-import this candidate to create a frozen artifact",Map.of());
        var report=validator.validatePackage(snapshot);
        if(!report.isValid()) throw new TaskValidationException(report.issues());
        var result=runtime.startAuthorPreview(ctx.username(),releaseId,"preview:"+releaseId+":"+commandId);
        audit.record("AUTHOR_SANDBOX_PREVIEW","task_instance",result.instanceId().toString(),null,"release="+releaseId);
        return result;
    }
}
