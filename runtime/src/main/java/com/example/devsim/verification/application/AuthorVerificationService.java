package com.example.devsim.verification.application;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.shared.error.TaskValidationException;
import com.example.devsim.task.application.ReleaseArtifactStore;
import com.example.devsim.task.application.TaskPackageManifestBuilder;
import com.example.devsim.task.application.TaskPackageValidator;
import com.example.devsim.task.application.TaskYamlLoader;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.example.devsim.tenant.application.AuditService;
import com.example.devsim.tenant.application.PermissionService;
import com.example.devsim.tenant.application.TenantContext;
import com.example.devsim.verification.domain.VerificationSpec;
import com.example.devsim.verification.infrastructure.VerificationJobStore;
import com.example.devsim.verification.infrastructure.VerificationJobStore.Job;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
@Profile("!cli")
public class AuthorVerificationService {
    private final VerificationJobStore jobs;
    private final TaskReleaseRepository releases;
    private final ReleaseArtifactStore artifacts;
    private final TaskPackageValidator validator;
    private final TaskYamlLoader loader;
    private final PermissionService permissions;
    private final AuditService audit;

    public AuthorVerificationService(VerificationJobStore jobs, TaskReleaseRepository releases, ReleaseArtifactStore artifacts,
                                     TaskPackageValidator validator, TaskYamlLoader loader, PermissionService permissions, AuditService audit) {
        this.jobs=jobs; this.releases=releases; this.artifacts=artifacts; this.validator=validator;
        this.loader=loader; this.permissions=permissions; this.audit=audit;
    }

    @Transactional
    public JobView start(UUID releaseId, UUID commandId) throws IOException {
        permissions.require(PermissionService.TASK_AUTHOR);
        permissions.requireAnyCapability("AUTHOR_TEST_EXECUTION");
        if (commandId==null) throw ApiException.badRequest("VERIFICATION_COMMAND_REQUIRED","commandId is required");
        var context=TenantContext.require();
        jobs.lock("author-job/"+context.tenantId());
        var prior=jobs.command(context.tenantId(),context.userId(),commandId);
        if (!prior.isEmpty()) {
            if (!releaseId.equals(prior.getFirst().releaseId())) throw ApiException.conflict("VERIFICATION_COMMAND_REUSED","Command ID belongs to another release",Map.of());
            return view(prior.getFirst());
        }
        var release=ownedRelease(releaseId);
        if (!Set.of("DRAFT","TESTED","REJECTED").contains(release.getStatus())) throw ApiException.conflict("VERIFICATION_CANDIDATE_REQUIRED","Use an unpublished candidate",Map.of());
        Path root=requiredSnapshot(release);
        var report=validator.validatePackage(root);
        if (!report.isValid()) throw new TaskValidationException(report.issues());
        var suite=VerificationProtocol.readSuite(root);
        var definition=loader.bindFromJson(release.getDefinitionJson());
        String image=definition.environment().sandbox().image();
        if (!image.matches("sha256:[0-9a-f]{64}")) throw ApiException.badRequest("VERIFICATION_IMAGE_NOT_LOCKED","Compile the course first; suites require an immutable image ID");
        if (jobs.pending(context.tenantId())>=20) throw new ApiException("VERIFICATION_QUEUE_FULL",HttpStatus.SERVICE_UNAVAILABLE,"Workspace verification queue is full",null);
        UUID id=UUID.randomUUID();
        jobs.insert(id,context.tenantId(),releaseId,context.userId(),context.username(),commandId,release.getPackageDigest(),TaskPackageManifestBuilder.sha256(root.resolve(VerificationProtocol.SUITE)),image);
        audit.record("AUTHOR_VERIFICATION_REQUEST","author_verification_job",id.toString(),null,"release="+releaseId+" cases="+suite.cases().size()*suite.repetitions());
        return get(id);
    }

    public JobView get(UUID id) { requireRead(); return view(find(id)); }
    public List<Job> list(UUID releaseId) { requireRead(); ownedRelease(releaseId); return jobs.list(TenantContext.requireTenantId(),releaseId); }
    public VerificationSpec plan(UUID releaseId) throws IOException { requireRead(); return VerificationProtocol.readPlan(requiredSnapshot(ownedRelease(releaseId))); }

    @Transactional
    public JobView cancel(UUID id) {
        permissions.require(PermissionService.TASK_AUTHOR);
        Job job=find(id);
        var context=TenantContext.require();
        if (!context.isPlatformAdmin() && !context.userId().equals(job.requestedBy())) throw new ApiException("VERIFICATION_CANCEL_DENIED",HttpStatus.FORBIDDEN,"Only the requester may cancel this job",null);
        jobs.cancel(context.tenantId(),id);
        audit.record("AUTHOR_VERIFICATION_CANCEL","author_verification_job",id.toString(),null,"cancel requested");
        return view(find(id));
    }

    /** New protocols are gated on both submit and approve; legacy packages retain their explicit static-only workflow. */
    public UUID requirePassed(TaskReleaseEntity release) {
        Path root=artifacts.snapshotPathOf(release);
        if (root==null || !VerificationProtocol.exists(root)) return null;
        try {
            var suite=VerificationProtocol.readSuite(root);
            UUID proof=jobs.passed(release.getTenantId(),release.getId(),release.getPackageDigest(),TaskPackageManifestBuilder.sha256(root.resolve(VerificationProtocol.SUITE)),suite.cases().size()*suite.repetitions());
            if (proof==null) {
                throw ApiException.conflict("AUTHOR_VERIFICATION_REQUIRED","A complete passing suite with cleaned resources is required for this exact artifact",Map.of("releaseId",release.getId()));
            }
            return proof;
        } catch (IOException invalid) { throw ApiException.badRequest("AUTHOR_SUITE_INVALID","Frozen author suite is unreadable"); }
    }

    public Path requiredSnapshot(TaskReleaseEntity release) {
        Path root=artifacts.snapshotPathOf(release);
        if(root==null) throw ApiException.badRequest("VERIFICATION_ARTIFACT_REQUIRED","A frozen package artifact is required");
        return root;
    }
    private TaskReleaseEntity ownedRelease(UUID id) {
        return releases.findById(id).filter(row -> row.getTenantId().equals(TenantContext.requireTenantId()))
                .orElseThrow(() -> ApiException.notFound("TASK_DEF_NOT_FOUND","Release not found in this workspace"));
    }
    private void requireRead() {
        if (!permissions.has(PermissionService.TASK_AUTHOR) && !permissions.has(PermissionService.TASK_REVIEW)) throw new ApiException("VERIFICATION_READ_DENIED",HttpStatus.FORBIDDEN,"Author or reviewer permission required",null);
        permissions.requireAnyCapability("TASK_AUTHORING","TASK_REVIEW","PERSONAL_LAB","AUTHOR_TEST_EXECUTION");
    }
    private Job find(UUID id) { return jobs.find(TenantContext.requireTenantId(),id).stream().findFirst().orElseThrow(() -> ApiException.notFound("VERIFICATION_JOB_NOT_FOUND","Verification job not found")); }
    private JobView view(Job job) { return new JobView(job,jobs.cases(job.id())); }
    public record JobView(Job job,List<VerificationJobStore.CaseResult> cases) {}
}
