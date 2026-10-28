package com.example.devsim.course.application;

import com.example.devsim.course.infrastructure.CourseLessonRepository;
import com.example.devsim.course.infrastructure.CourseReleaseRepository;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.application.PackageSnapshotFiles;
import com.example.devsim.task.application.TaskPackageManifestBuilder;
import com.example.devsim.task.infrastructure.TaskArtifactRepository;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.example.devsim.tenant.application.AuditService;
import com.example.devsim.tenant.application.PermissionService;
import com.example.devsim.tenant.application.TenantContext;
import com.example.devsim.verification.application.AuthorVerificationService;
import com.example.devsim.verification.infrastructure.VerificationJobStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@Profile("!cli")
public class CoursePublicationService {
    private final CourseReleaseRepository courses;
    private final CourseLessonRepository lessons;
    private final TaskReleaseRepository releases;
    private final TaskArtifactRepository artifacts;
    private final AuthorVerificationService verification;
    private final VerificationJobStore jobs;
    private final CourseImportService queries;
    private final PermissionService permissions;
    private final AuditService audit;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public CoursePublicationService(CourseReleaseRepository courses,CourseLessonRepository lessons,TaskReleaseRepository releases,
                                    TaskArtifactRepository artifacts,AuthorVerificationService verification,VerificationJobStore jobs,
                                    CourseImportService queries,PermissionService permissions,AuditService audit,JdbcTemplate jdbc,ObjectMapper json) {
        this.courses=courses;this.lessons=lessons;this.releases=releases;this.artifacts=artifacts;this.verification=verification;
        this.jobs=jobs;this.queries=queries;this.permissions=permissions;this.audit=audit;this.jdbc=jdbc;this.json=json;
    }

    @Transactional(rollbackFor=Exception.class)
    public CourseImportService.CourseView publish(UUID id) throws IOException {
        permissions.require(PermissionService.TASK_REVIEW);
        permissions.requireAnyCapability("TASK_REVIEW","PERSONAL_LAB");
        var context=TenantContext.require();
        jobs.lock("course-publish/"+context.tenantId()+"/"+id);
        var course=courses.findByTenantIdAndId(context.tenantId(),id).orElseThrow(() -> ApiException.notFound("COURSE_NOT_FOUND","Course candidate not found"));
        if("PUBLISHED".equals(course.getStatus())) return queries.get(id);
        var artifact=artifacts.findById(course.getArtifactId()).orElseThrow();
        Path root=Path.of(artifact.getStorageUri());
        PackageSnapshotFiles.verify(root,json.readValue(artifact.getManifestJson(),TaskPackageManifestBuilder.PackageManifest.class));
        var source=json.readTree(Files.readString(root.resolve("course.json")));
        if(!source.hasNonNull("goalMappings")) throw ApiException.conflict("COURSE_GOAL_MAPPING_REQUIRED","Map every course outcome to a verified required goal before publication",Map.of());
        var children=lessons.findByTenantIdAndCourseReleaseIdOrderByLessonOrder(context.tenantId(),id);
        // Shared row locks keep the publication decision consistent with concurrent task deprecation.
        for(UUID release:children.stream().map(row -> row.getTaskReleaseId()).sorted().toList()) jdbc.queryForList("select id from task_release where tenant_id=? and id=? for share",context.tenantId(),release);
        for(var child:children) {
            var release=releases.findById(child.getTaskReleaseId()).orElseThrow();
            if(!"PUBLISHED".equals(release.getStatus())) throw ApiException.conflict("COURSE_TASK_NOT_PUBLISHED","All exact child versions must be independently reviewed",Map.of("lesson",child.getLessonKey()));
            UUID proof=verification.requirePassed(release);
            if(proof==null) throw ApiException.conflict("COURSE_AUTHOR_SUITE_REQUIRED","Every lesson requires a passing author suite",Map.of("lesson",child.getLessonKey()));
            jdbc.update("insert into course_verification_proof(tenant_id,course_release_id,task_release_id,verification_job_id) values (?,?,?,?)",context.tenantId(),id,release.getId(),proof);
        }
        course.publishVerified();courses.saveAndFlush(course);
        audit.record("COURSE_PUBLISH","course_release",id.toString(),"DRAFT/STATIC_ONLY","PUBLISHED/AUTHOR_VERIFIED digest="+course.getPackageDigest());
        return queries.get(id);
    }

    public List<Map<String,Object>> proof(UUID id) {
        queries.get(id); // Tenant and author/reviewer read checks are identical to the course read API.
        return jdbc.queryForList("select task_release_id,verification_job_id from course_verification_proof where tenant_id=? and course_release_id=? order by task_release_id",TenantContext.requireTenantId(),id);
    }
}
