package com.example.devsim.runtime.application;

import com.example.devsim.runtime.infrastructure.CheckExecutionEntity;
import com.example.devsim.runtime.infrastructure.CheckExecutionRepository;
import com.example.devsim.runtime.infrastructure.EvidenceEntity;
import com.example.devsim.runtime.infrastructure.EvidenceRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.sandbox.application.SandboxCoordinator;
import com.example.devsim.sandbox.infrastructure.SandboxInstanceEntity;
import com.example.devsim.shared.events.EventPublisher;
import com.example.devsim.shared.outbox.OutboxEventEntity;
import com.example.devsim.shared.outbox.OutboxEventRepository;
import com.example.devsim.task.application.TaskCatalogService;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Instructor/admin instance observation (docs §12.1 admin endpoints). Read models only
 * plus the audited force-terminate command; ownership checks are bypassed deliberately
 * (callers are role-gated at the controller).
 */
@Service
@Profile("!cli")
public class InstanceObservationService {

    private final TaskInstanceRepository instances;
    private final TaskReleaseRepository releases;
    private final TaskCatalogService catalog;
    private final SandboxCoordinator sandboxCoordinator;
    private final OutboxEventRepository outbox;
    private final CheckExecutionRepository executions;
    private final EvidenceRepository evidence;
    private final TaskRuntimeService runtime;
    private final EventPublisher events;

    public InstanceObservationService(TaskInstanceRepository instances, TaskReleaseRepository releases,
                                      TaskCatalogService catalog, SandboxCoordinator sandboxCoordinator,
                                      OutboxEventRepository outbox, CheckExecutionRepository executions,
                                      EvidenceRepository evidence, TaskRuntimeService runtime,
                                      EventPublisher events) {
        this.instances = instances;
        this.releases = releases;
        this.catalog = catalog;
        this.sandboxCoordinator = sandboxCoordinator;
        this.outbox = outbox;
        this.executions = executions;
        this.evidence = evidence;
        this.runtime = runtime;
        this.events = events;
    }

    public List<InstanceListItem> listInstances() {
        // ADR-003：租户管理员/教师只看本租户实例；平台管理员保留跨租户全量（过渡，见 ADR-003 D5）
        var ctx = com.example.devsim.tenant.application.TenantContext.current();
        List<TaskInstanceEntity> rows = ctx != null && !ctx.isPlatformAdmin()
                ? instances.findByTenantIdOrderByCreatedAtDesc(ctx.tenantId())
                : instances.findAllByOrderByCreatedAtDesc();
        // 同一 release 只解析一次定义快照
        Map<UUID, TaskReleaseEntity> releaseCache = new HashMap<>();
        return rows.stream().map(row -> {
            TaskReleaseEntity release = releaseCache.computeIfAbsent(row.getReleaseId(),
                    id -> releases.findById(id).orElse(null));
            String taskKey = null;
            String taskTitle = null;
            if (release != null) {
                TaskDefinition def = catalog.loadDefinition(release);
                taskKey = def.metadata().id();
                taskTitle = def.metadata().title();
            }
            String sandboxStatus = sandboxCoordinator.statusOf(row.getId())
                    .map(SandboxInstanceEntity::getStatus).orElse(null);
            return new InstanceListItem(row.getId(), row.getUserId(), row.getReleaseId(),
                    taskKey, taskTitle, row.getStatus(), sandboxStatus,
                    row.getStartedAt(), row.getExpiresAt(), row.getCompletedAt());
        }).toList();
    }

    public InstanceDetail detail(UUID instanceId) {
        TaskRuntimeService.TaskInstanceView view = runtime.getView(instanceId, null);
        SandboxInstanceEntity sandbox = sandboxCoordinator.statusOf(instanceId).orElse(null);
        List<TimelineEntry> timeline = outbox
                .findByAggregateTypeAndAggregateIdOrderByOccurredAtAsc("task_instance", instanceId)
                .stream()
                .map(e -> new TimelineEntry(e.getEventType(), e.getPayloadJson(), e.getOccurredAt()))
                .toList();
        List<EvidenceItem> evidenceItems = executions
                .findByTaskInstanceIdOrderByStartedAtDesc(instanceId).stream()
                .flatMap(exec -> evidence.findByCheckExecutionId(exec.getId()).stream())
                .map(e -> new EvidenceItem(e.getId(), e.getCheckExecutionId(), e.getKind(),
                        e.getSummary(), e.getSensitivity(), e.isRedacted()))
                .toList();
        return new InstanceDetail(view,
                sandbox == null ? null : sandbox.getStatus(),
                sandbox == null ? null : sandbox.getProvider(),
                sandbox == null ? null : sandbox.getExternalRef(),
                sandbox == null ? null : sandbox.getLeaseExpiresAt(),
                timeline, evidenceItems);
    }

    /** 平台管理员强杀：复用 terminate（跳过 owner 校验），并落 admin-action 审计事件。 */
    public TaskRuntimeService.TaskInstanceView forceTerminate(UUID instanceId, String actor) {
        TaskRuntimeService.TaskInstanceView view = runtime.terminate(instanceId, null);
        events.publish("task_instance", instanceId, "admin-action",
                Map.of("action", "force-terminate", "actor", actor));
        return view;
    }

    public record InstanceListItem(UUID instanceId, String userId, UUID releaseId,
                                   String taskKey, String taskTitle, String status, String sandboxStatus,
                                   Instant startedAt, Instant expiresAt, Instant completedAt) {
    }

    public record TimelineEntry(String eventType, String payloadJson, Instant occurredAt) {
    }

    public record EvidenceItem(UUID id, UUID checkExecutionId, String kind, String summary,
                               String sensitivity, boolean redacted) {
    }

    public record InstanceDetail(TaskRuntimeService.TaskInstanceView view,
                                 String sandboxStatus, String sandboxProvider, String sandboxExternalRef,
                                 Instant sandboxLeaseExpiresAt,
                                 List<TimelineEntry> timeline, List<EvidenceItem> evidence) {
    }
}
