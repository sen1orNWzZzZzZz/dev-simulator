package com.example.devsim.runtime.application;

import com.example.devsim.runtime.application.activity.ActivityRecorder;
import com.example.devsim.runtime.domain.StepStatus;
import com.example.devsim.runtime.domain.TaskInstanceStatus;
import com.example.devsim.runtime.infrastructure.StepInstanceEntity;
import com.example.devsim.runtime.infrastructure.StepInstanceRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.sandbox.application.SandboxCoordinator;
import com.example.devsim.sandbox.domain.ProvisionRequest;
import com.example.devsim.sandbox.domain.SandboxHandle;
import com.example.devsim.shared.events.EventPublisher;
import com.example.devsim.shared.time.SimpleDuration;
import com.example.devsim.task.application.TaskCatalogService;
import com.example.devsim.task.domain.EnvironmentSpec;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.task.infrastructure.TaskDefinitionRepository;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Runs sandbox provisioning off the request thread. On success the instance moves
 * PROVISIONING → RUNNING and dependency-free steps unlock; on failure → BLOCKED.
 * No DB transaction is held across Docker calls.
 */
@Component
@Profile("!cli")
public class InstanceProvisioner {

    private static final Logger log = LoggerFactory.getLogger(InstanceProvisioner.class);

    private final TaskInstanceRepository instances;
    private final StepInstanceRepository steps;
    private final TaskReleaseRepository releases;
    private final TaskDefinitionRepository definitions;
    private final TaskCatalogService catalog;
    private final com.example.devsim.task.application.ReleaseArtifactStore artifactStore;
    private final SandboxCoordinator sandboxCoordinator;
    private final EventPublisher events;
    private final ActivityRecorder activity;

    public InstanceProvisioner(TaskInstanceRepository instances, StepInstanceRepository steps,
                               TaskReleaseRepository releases, TaskDefinitionRepository definitions,
                               TaskCatalogService catalog,
                               com.example.devsim.task.application.ReleaseArtifactStore artifactStore,
                               SandboxCoordinator sandboxCoordinator,
                               EventPublisher events, ActivityRecorder activity) {
        this.instances = instances;
        this.steps = steps;
        this.releases = releases;
        this.definitions = definitions;
        this.catalog = catalog;
        this.artifactStore = artifactStore;
        this.sandboxCoordinator = sandboxCoordinator;
        this.events = events;
        this.activity = activity;
    }

    /** Fired by TaskRuntimeService inside the start transaction; consumed AFTER_COMMIT. */
    public record ProvisionRequestedEvent(UUID instanceId) {
    }

    @Async
    @org.springframework.transaction.event.TransactionalEventListener(
            phase = org.springframework.transaction.event.TransactionPhase.AFTER_COMMIT)
    public void onProvisionRequested(ProvisionRequestedEvent event) {
        provisionAsync(event.instanceId());
    }

    public void provisionAsync(UUID instanceId) {
        TaskInstanceEntity instance = instances.findById(instanceId).orElse(null);
        if (instance == null || !TaskInstanceStatus.PROVISIONING.name().equals(instance.getStatus())) {
            return; // terminated meanwhile or replayed
        }
        try {
            TaskReleaseEntity release = releases.findById(instance.getReleaseId()).orElseThrow();
            TaskDefinition def = catalog.loadDefinition(release);
            // BE-003：已发布实例只从 artifact store 的只读快照启动；作者源目录的后续
            // 修改不得影响运行内容。无 artifact 的历史 release 回退到登记目录（兼容期）。
            Path snapshot = artifactStore.snapshotPathOf(release);
            String packageDir = snapshot != null ? snapshot.toString()
                    : definitions.findById(release.getTaskDefinitionId())
                    .map(d -> d.getPackageDir()).orElse(null);

            SandboxHandle handle = sandboxCoordinator.provision(instanceId, instance.getTenantId(),
                    toProvisionRequest(instanceId, def, packageDir));

            // P2 竞态修复：Docker 调用期间用户可能已 terminate——落库前重查状态，
            // 不再是 PROVISIONING 就立即销毁刚建好的沙箱并放弃（避免"终止了又复活"+容器泄漏）。
            TaskInstanceEntity fresh = instances.findById(instanceId).orElse(null);
            if (fresh == null || !TaskInstanceStatus.PROVISIONING.name().equals(fresh.getStatus())) {
                sandboxCoordinator.destroy(instanceId);
                log.info("Instance {} left PROVISIONING during docker call; fresh sandbox destroyed", instanceId);
                return;
            }
            instance = fresh;

            UUID sandboxRowId = sandboxCoordinator.statusOf(instanceId)
                    .map(com.example.devsim.sandbox.infrastructure.SandboxInstanceEntity::getId)
                    .orElseThrow(() -> new IllegalStateException("sandbox row missing after provision"));
            instance.markRunning(sandboxRowId, leaseExpiresAt(def));
            instances.save(instance);

            unlockRootSteps(instanceId, def);
            events.publish("task_instance", instanceId, "sandbox-status", Map.of("status", "RUNNING"));
            // ADR-002 D5：沙箱就绪进入操作时间线（答疑可据此区分"还没开始操作"与"操作缺失"）
            activity.record(instance.getTenantId(), instanceId, instance.getUserId(), null,
                    "sandbox.started",
                    ActivityRecorder.SOURCE_LIFECYCLE, ActivityRecorder.TRUST_PLATFORM, Map.of());
            log.info("Instance {} RUNNING", instanceId);
        } catch (Exception e) {
            log.error("Provision failed for instance {}: {}", instanceId, e.getMessage());
            instance.transitionTo(TaskInstanceStatus.BLOCKED.name());
            instances.save(instance);
            events.publish("task_instance", instanceId, "sandbox-status",
                    Map.of("status", "BLOCKED", "reason", String.valueOf(e.getMessage())));
        }
    }

    /** M2: 任务未声明 sandbox.timeout 时的统一默认租约（两处计算共用，避免双轨不一致）。 */
    static final Duration DEFAULT_LEASE = Duration.ofMinutes(45);

    static Duration leaseOf(TaskDefinition def) {
        String timeout = def.environment().sandbox().timeout();
        return timeout == null ? DEFAULT_LEASE : SimpleDuration.parse(timeout);
    }

    private ProvisionRequest toProvisionRequest(UUID instanceId, TaskDefinition def, String packageDir) {
        EnvironmentSpec env = def.environment();
        String containerPath = env.workspace() != null && env.workspace().path() != null
                ? env.workspace().path() : "/workspace";
        String starterHostPath = null;
        if (packageDir != null && env.workspace() != null && env.workspace().template() != null) {
            starterHostPath = Path.of(packageDir).resolve(env.workspace().template()).toString();
        }
        return new ProvisionRequest(
                UUID.randomUUID().toString(),
                instanceId.toString(),
                env.sandbox().image(),
                new ProvisionRequest.ResourceLimit(env.sandbox().cpu(), env.sandbox().memory(), env.sandbox().pids()),
                new ProvisionRequest.WorkspaceMount(starterHostPath, containerPath),
                env.network() == null ? new ProvisionRequest.NetworkPolicy("none", List.of())
                        : new ProvisionRequest.NetworkPolicy(env.network().outbound(),
                                env.network().allowDomains() == null ? List.of() : env.network().allowDomains()),
                env.variables() == null ? Map.of() : env.variables(),
                leaseOf(def));
    }

    private void unlockRootSteps(UUID instanceId, TaskDefinition def) {
        List<StepInstanceEntity> rows = steps.findByTaskInstanceId(instanceId);
        for (var stepDef : def.steps()) {
            if (stepDef.dependsOn() == null || stepDef.dependsOn().isEmpty()) {
                rows.stream().filter(r -> r.getStepKey().equals(stepDef.id())).findFirst()
                        .ifPresent(row -> {
                            row.setStatus(StepStatus.AVAILABLE.name());
                            steps.save(row);
                            events.publish("task_instance", instanceId, "step-status",
                                    Map.of("stepId", stepDef.id(), "status", "AVAILABLE"));
                        });
            }
        }
    }

    private java.time.Instant leaseExpiresAt(TaskDefinition def) {
        return java.time.Instant.now().plus(leaseOf(def));
    }
}
