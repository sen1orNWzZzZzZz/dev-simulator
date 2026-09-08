package com.example.devsim.task.application;

import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

/** Read side of the task catalog: published releases for students to start. */
@Service
@Profile("!cli")
public class TaskCatalogService {

    private final TaskReleaseRepository releases;
    private final TaskYamlLoader loader;
    private final com.example.devsim.tenant.application.TenantService tenantService;

    public TaskCatalogService(TaskReleaseRepository releases, TaskYamlLoader loader,
                              com.example.devsim.tenant.application.TenantService tenantService) {
        this.releases = releases;
        this.loader = loader;
        this.tenantService = tenantService;
    }

    /** ADR-003 §10：目录 = 平台公共任务 + 当前工作空间租户任务（匿名仅平台）。 */
    public List<CatalogEntry> publishedCatalog() {
        java.util.List<java.util.UUID> visibleTenants = new java.util.ArrayList<>();
        visibleTenants.add(tenantService.platformTenantId());
        var ctx = com.example.devsim.tenant.application.TenantContext.current();
        if (ctx != null && !visibleTenants.contains(ctx.tenantId())) {
            visibleTenants.add(ctx.tenantId());
        }
        return releases.findByStatusAndTenantIdInOrderByPublishedAtDesc("PUBLISHED", visibleTenants)
                .stream()
                .map(this::toEntry)
                .toList();
    }

    public TaskDefinition loadDefinition(TaskReleaseEntity release) {
        try {
            return loader.bindFromJson(release.getDefinitionJson());
        } catch (IOException e) {
            throw new IllegalStateException("Stored release " + release.getId() + " failed to bind", e);
        }
    }

    private CatalogEntry toEntry(TaskReleaseEntity release) {
        TaskDefinition def = loadDefinition(release);
        return new CatalogEntry(
                release.getId(),
                def.metadata().id(),
                def.metadata().version(),
                def.metadata().title(),
                def.metadata().description(),
                def.metadata().difficulty(),
                def.metadata().estimatedDuration(),
                def.metadata().tags() == null ? List.of() : def.metadata().tags(),
                def.observability() != null && def.observability().enabled());
    }

    public record CatalogEntry(UUID releaseId, String taskKey, String version, String title,
                               String description, String difficulty, String estimatedDuration,
                               List<String> tags, boolean observabilityEnabled) {
    }
}
