package com.example.devsim.runtime.application;

import com.example.devsim.runtime.application.activity.ActivityRecorder;
import com.example.devsim.runtime.domain.StepStatus;
import com.example.devsim.runtime.domain.TaskInstanceStateMachine;
import com.example.devsim.runtime.domain.TaskInstanceStatus;
import com.example.devsim.runtime.infrastructure.CheckExecutionEntity;
import com.example.devsim.runtime.infrastructure.CheckExecutionRepository;
import com.example.devsim.runtime.infrastructure.StepInstanceEntity;
import com.example.devsim.runtime.infrastructure.StepInstanceRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.sandbox.application.SandboxCoordinator;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.shared.events.EventPublisher;
import com.example.devsim.task.application.TaskCatalogService;
import com.example.devsim.task.domain.StepDefinition;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Instance lifecycle commands and the aggregate read model for the workbench.
 * State transitions always go through the centralized state machines; sandbox side
 * effects happen outside DB transactions (async provisioner).
 */
@Service
@Profile("!cli")
public class TaskRuntimeService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(TaskRuntimeService.class);

    private final TaskInstanceRepository instances;
    private final StepInstanceRepository steps;
    private final CheckExecutionRepository executions;
    private final TaskReleaseRepository releases;
    private final TaskCatalogService catalog;
    private final SandboxCoordinator sandboxCoordinator;
    private final EventPublisher events;
    private final ActivityRecorder activity;
    private final com.example.devsim.tenant.application.TenantService tenantService;
    private final org.springframework.context.ApplicationEventPublisher springEvents;
    private final long maxRenewMinutes;
    private final Duration maxTotalLease;
    private final Duration leaseWarnBefore;
    private final long maxActiveInstancesPerUser;

    /** 占用资源配额的非终态：创建中/运行中/异常都各持有一份沙箱。 */
    private static final List<String> ACTIVE_STATUSES =
            List.of("CREATED", "PROVISIONING", "RUNNING", "BLOCKED");

    /** 活跃状态判定（TeachingService 换绑防御等场景复用同一语义，避免双份状态清单）。 */
    public static boolean isActiveStatus(String status) {
        return ACTIVE_STATUSES.contains(status);
    }

    public TaskRuntimeService(TaskInstanceRepository instances, StepInstanceRepository steps,
                              CheckExecutionRepository executions, TaskReleaseRepository releases,
                              TaskCatalogService catalog, SandboxCoordinator sandboxCoordinator,
                              EventPublisher events, ActivityRecorder activity,
                              com.example.devsim.tenant.application.TenantService tenantService,
                              org.springframework.context.ApplicationEventPublisher springEvents,
                              @Value("${devsim.lease.max-renew-minutes:60}") long maxRenewMinutes,
                              @Value("${devsim.lease.max-total-hours:8}") long maxTotalHours,
                              @Value("${devsim.lease.warn-before:5m}") String leaseWarnBefore,
                              @Value("${devsim.runtime.max-active-instances-per-user:3}") long maxActiveInstancesPerUser) {
        this.instances = instances;
        this.steps = steps;
        this.executions = executions;
        this.releases = releases;
        this.catalog = catalog;
        this.sandboxCoordinator = sandboxCoordinator;
        this.events = events;
        this.activity = activity;
        this.tenantService = tenantService;
        this.springEvents = springEvents;
        this.maxRenewMinutes = maxRenewMinutes;
        this.maxTotalLease = Duration.ofHours(maxTotalHours);
        // 与 LeaseReaper 相同的解析方式（"5m" → PT5M），保持两处一致
        this.leaseWarnBefore = Duration.parse("PT" + leaseWarnBefore);
        this.maxActiveInstancesPerUser = maxActiveInstancesPerUser;
    }

    /** Idempotent start: same user + Idempotency-Key replays the original instance. */
    @Transactional
    public TaskInstanceView start(String userId, UUID releaseId, String idempotencyKey) {
        return doStart(userId, releaseId, idempotencyKey, true, true, "PERSONAL_PRACTICE");
    }

    /** Entry point for the permission-checked authoring service; preview never binds a teaching submission. */
    @Transactional
    public TaskInstanceView startAuthorPreview(String userId, UUID releaseId, String idempotencyKey) {
        return doStart(userId, releaseId, idempotencyKey, false, false, "AUTHOR_PREVIEW");
    }

    /**
     * BE-001（实施方案 §7.2 不变量 6）：正式作业的 Attempt 专属实例启动。
     * 与自由练习 start() 的关键差异：
     * - 恢复边界按 (tenantId, userId, assignmentId) 而非 release——自由练习实例
     *   （assignment_id 为 null）与其他作业的实例永远不会被复用/重挂；
     * - 幂等键命中但绑定不同 assignment/submission 时报 409（键越界，而非静默错挂）；
     * - 实例在创建时即原子绑定教学上下文，不存在"先建实例、事后补挂"的中间态；
     * - attemptLimit 在"新建实例"这一刻执行（评审整改）：每创建一个实例计为一次 Attempt，
     *   幂等重放与活跃实例恢复不消耗次数。
     *
     * @param attemptLimit 作业配置的尝试上限（>=1，由 assignment.attempt_limit 提供）
     * @param idempotencyKey 幂等边界由调用方组成为 tenantId+assignmentId+userId+attempt+客户端键
     */
    @Transactional
    public TaskInstanceView startForAttempt(String userId, UUID releaseId, UUID assignmentId,
                                            UUID submissionId, int attemptLimit,
                                            String usagePurpose, String idempotencyKey) {
        java.util.UUID tenantId = com.example.devsim.tenant.application.TenantContext.requireTenantId();
        if (idempotencyKey != null) {
            var replay = instances.findByTenantIdAndUserIdAndIdempotencyKey(tenantId, userId, idempotencyKey);
            if (replay.isPresent()) {
                TaskInstanceEntity found = replay.get();
                if (!assignmentId.equals(found.getAssignmentId()) || !submissionId.equals(found.getSubmissionId())) {
                    throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED",
                            "Idempotency-Key already used by another assignment attempt",
                            Map.of("instanceId", found.getId().toString()));
                }
                return getView(found.getId(), userId);
            }
        }
        TaskReleaseEntity release = releases.findById(releaseId)
                .orElseThrow(() -> ApiException.notFound("TASK_DEF_NOT_FOUND", "Release not found: " + releaseId));
        assertReleaseVisible(release);
        if (!"PUBLISHED".equals(release.getStatus())) {
            throw ApiException.conflict("ASSIGNMENT_RELEASE_NOT_PUBLISHED",
                    "Release is not PUBLISHED", Map.of("currentStatus", release.getStatus()));
        }
        // Attempt 内恢复：租约期内本作业已有活跃实例则直接续用（同一 Attempt 语义）
        var active = instances.findFirstByTenantIdAndUserIdAndAssignmentIdAndStatusInOrderByCreatedAtDesc(
                tenantId, userId, assignmentId, ACTIVE_STATUSES);
        if (active.isPresent()) {
            TaskInstanceEntity found = active.get();
            if (!submissionId.equals(found.getSubmissionId())) {
                // 同作业不同 Attempt 各有专属实例：上一 Attempt 的活跃实例不得复用
                throw ApiException.conflict("ATTEMPT_INSTANCE_ACTIVE",
                        "Previous attempt still has an active instance; terminate it first",
                        Map.of("instanceId", found.getId().toString()));
            }
            activity.record(tenantId, found.getId(), userId, null, "sandbox.reconnected",
                    ActivityRecorder.SOURCE_LIFECYCLE, ActivityRecorder.TRUST_PLATFORM, Map.of());
            return getView(found.getId(), userId);
        }
        // 评审整改（BE-001 补充）：Attempt 次数限制——只有走到这里才会真正新建实例，
        // 计数 = 本提交历史创建过的实例数（含已回收），超限拒绝
        long usedAttempts = instances.countByTenantIdAndSubmissionId(tenantId, submissionId);
        if (usedAttempts >= attemptLimit) {
            throw ApiException.conflict("ATTEMPT_LIMIT_EXCEEDED",
                    "Attempt limit reached for this assignment",
                    Map.of("limit", attemptLimit, "used", usedAttempts));
        }
        long activeCount = instances.countByTenantIdAndUserIdAndStatusIn(tenantId, userId, ACTIVE_STATUSES);
        if (activeCount >= maxActiveInstancesPerUser) {
            throw ApiException.conflict("Active instance limit reached",
                    Map.of("limit", maxActiveInstancesPerUser, "active", activeCount));
        }
        TaskDefinition definition = catalog.loadDefinition(release);

        TaskInstanceEntity instance = new TaskInstanceEntity(
                UUID.randomUUID(), tenantId, userId, releaseId,
                TaskInstanceStatus.CREATED.name(), idempotencyKey);
        instance.attachTeachingContext(usagePurpose, assignmentId, submissionId);
        instances.save(instance);
        for (StepDefinition step : definition.steps()) {
            steps.save(new StepInstanceEntity(
                    UUID.randomUUID(), tenantId, instance.getId(), step.id(), StepStatus.LOCKED.name()));
        }
        transition(instance, TaskInstanceStatus.PROVISIONING);
        events.publish("task_instance", instance.getId(), "sandbox-status",
                Map.of("status", "PROVISIONING"));
        springEvents.publishEvent(new InstanceProvisioner.ProvisionRequestedEvent(instance.getId()));
        return getView(instance.getId(), userId);
    }

    private TaskInstanceView doStart(String userId, UUID releaseId, String idempotencyKey,
                                     boolean requirePublished, boolean resumeExisting, String usagePurpose) {
        // ADR-003：实例归属当前工作空间租户；异步 provision 从实例行恢复租户（§18.4）
        java.util.UUID tenantId = com.example.devsim.tenant.application.TenantContext.requireTenantId();
        if (idempotencyKey != null) {
            var replay = instances.findByTenantIdAndUserIdAndIdempotencyKey(tenantId, userId, idempotencyKey);
            if (replay.isPresent()) {
                if (!releaseId.equals(replay.get().getReleaseId()) || !usagePurpose.equals(replay.get().getUsagePurpose())) {
                    throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED", "Start key belongs to a different release or usage purpose", Map.of());
                }
                return getView(replay.get().getId(), userId);
            }
        }
        TaskReleaseEntity release = releases.findById(releaseId)
                .orElseThrow(() -> ApiException.notFound("TASK_DEF_NOT_FOUND", "Release not found: " + releaseId));
        assertReleaseVisible(release);
        // 重连语义：租约期内已有活跃实例（含 DEPRECATED 版本的运行中实例）直接复用，
        // 退出实验再进来不必新建沙箱。reset 显式重建，不走此分支。
        if (resumeExisting) {
            var active = instances.findFirstByTenantIdAndUserIdAndReleaseIdAndStatusInOrderByCreatedAtDesc(
                    tenantId, userId, releaseId, ACTIVE_STATUSES);
            if (active.isPresent() && usagePurpose.equals(active.get().getUsagePurpose())) {
                log.info("Reusing active instance {} for user {} on release {}",
                        active.get().getId(), userId, releaseId);
                // ADR-002 D5：租约期内重连是诊断相关的生命周期事件
                activity.record(tenantId, active.get().getId(), userId, null, "sandbox.reconnected",
                        ActivityRecorder.SOURCE_LIFECYCLE, ActivityRecorder.TRUST_PLATFORM, Map.of());
                return getView(active.get().getId(), userId);
            }
        }
        // docs §9.1：只有 PUBLISHED 版本可启动；DEPRECATED 历史实例继续运行但默认不再新建。
        // reset 是本实例已锁定版本的内部重建，豁免该校验（P2 修复：弃用后实例可重置不可新建）。
        if (requirePublished && !"PUBLISHED".equals(release.getStatus())) {
            throw ApiException.conflict("Release is not PUBLISHED",
                    Map.of("currentStatus", release.getStatus()));
        }
        // P1：每用户活跃实例上限，防止容器资源被无意/有意打爆
        long active = instances.countByTenantIdAndUserIdAndStatusIn(tenantId, userId, ACTIVE_STATUSES);
        if (active >= maxActiveInstancesPerUser) {
            throw ApiException.conflict("Active instance limit reached",
                    Map.of("limit", maxActiveInstancesPerUser, "active", active));
        }
        TaskDefinition definition = catalog.loadDefinition(release);

        TaskInstanceEntity instance = new TaskInstanceEntity(
                UUID.randomUUID(), tenantId, userId, releaseId,
                TaskInstanceStatus.CREATED.name(), idempotencyKey);
        instance.attachTeachingContext(usagePurpose, null, null);
        instances.save(instance);
        for (StepDefinition step : definition.steps()) {
            steps.save(new StepInstanceEntity(
                    UUID.randomUUID(), tenantId, instance.getId(), step.id(), StepStatus.LOCKED.name()));
        }
        transition(instance, TaskInstanceStatus.PROVISIONING);
        events.publish("task_instance", instance.getId(), "sandbox-status",
                Map.of("status", "PROVISIONING"));

        // 事务提交后再触发异步 provision（@TransactionalEventListener AFTER_COMMIT），
        // 避免异步线程读到未提交的实例行而静默跳过。
        springEvents.publishEvent(new InstanceProvisioner.ProvisionRequestedEvent(instance.getId()));
        return getView(instance.getId(), userId);
    }

    public TaskInstanceView getView(UUID instanceId, String userId) {
        TaskInstanceEntity instance = loadOwned(instanceId, userId);
        TaskReleaseEntity release = releases.findById(instance.getReleaseId())
                .orElseThrow(() -> ApiException.notFound("TASK_DEF_NOT_FOUND", "Release missing for instance"));
        TaskDefinition definition = catalog.loadDefinition(release);

        List<StepInstanceEntity> stepRows = steps.findByTaskInstanceId(instanceId);
        Map<String, StepInstanceEntity> byKey = new HashMap<>();
        stepRows.forEach(s -> byKey.put(s.getStepKey(), s));

        List<StepView> stepViews = definition.steps().stream().map(def -> {
            StepInstanceEntity row = byKey.get(def.id());
            List<CheckExecutionEntity> recent = row == null ? List.of()
                    : executions.findByStepInstanceIdOrderByStartedAtDesc(row.getId());
            CheckSummary latest = recent.stream().findFirst().map(e -> new CheckSummary(
                    e.getId(), e.getCheckKey(), e.getStatus(), e.getSummary(), e.getEndedAt())).orElse(null);
            return new StepView(def.id(), def.title(), def.objective(), def.instructions(),
                    def.dependsOn() == null ? List.of() : def.dependsOn(),
                    def.isOptional(),
                    row == null ? "LOCKED" : row.getStatus(),
                    row == null ? 0 : row.getAttemptCount(),
                    latest);
        }).toList();

        String sandboxStatus = sandboxCoordinator.statusOf(instanceId)
                .map(s -> s.getStatus()).orElse("REQUESTED");

        return new TaskInstanceView(
                instance.getId(), instance.getUserId(), release.getId(),
                definition.metadata().id(), definition.metadata().title(), definition.metadata().version(),
                instance.getStatus(), sandboxStatus,
                instance.getStartedAt(), instance.getCompletedAt(), instance.getExpiresAt(),
                stepViews, instance.getUsagePurpose(), instance.getAssignmentId());
    }

    @Transactional
    public TaskInstanceView terminate(UUID instanceId, String userId) {
        TaskInstanceEntity instance = loadOwned(instanceId, userId);
        transition(instance, TaskInstanceStatus.TERMINATED);
        events.publish("task_instance", instanceId, "sandbox-status", Map.of("status", "TERMINATED"));
        // Docker side effects outside the transaction.
        sandboxCoordinator.destroy(instanceId);
        return getView(instanceId, userId);
    }

    /**
     * Task-level reset: terminate the current instance and provision a fresh one of the
     * same release (doc: expired/reset instances are rebuilt, never rolled back in place).
     * Returns the NEW instance id.
     */
    @Transactional
    public TaskInstanceView reset(UUID instanceId, String userId) {
        TaskInstanceEntity instance = loadOwned(instanceId, userId);
        if (instance.getAssignmentId() != null) {
            throw ApiException.conflict("ASSIGNMENT_RESET_REQUIRED", "Terminate this instance and restart from the assignment so attempt limits remain enforced", Map.of());
        }
        UUID releaseId = instance.getReleaseId();
        // COMPLETED/EXPIRED 的实例仍持有沙箱资源，reset 必须先回收；只有已 TERMINATED 才跳过。
        if (TaskInstanceStatus.valueOf(instance.getStatus()) != TaskInstanceStatus.TERMINATED) {
            transition(instance, TaskInstanceStatus.TERMINATED);
            sandboxCoordinator.destroy(instanceId);
        }
        // 实例已锁定该 release，重建豁免 PUBLISHED 校验（弃用任务的历史实例可重置但不可新建）
        TaskInstanceView fresh = doStart(userId, releaseId, null, false, false,
                "AUTHOR_PREVIEW".equals(instance.getUsagePurpose()) ? "AUTHOR_PREVIEW" : "PERSONAL_PRACTICE");
        // ADR-002 D5：reset 事件落在旧实例时间线上（新实例另起一条时间线）
        activity.record(instance.getTenantId(), instanceId, userId, null, "sandbox.reset",
                ActivityRecorder.SOURCE_LIFECYCLE, ActivityRecorder.TRUST_PLATFORM,
                Map.of("newInstanceId", fresh.instanceId().toString()));
        return fresh;
    }

    /**
     * Lease renew (docs §5.4): owner-only, RUNNING-only, platform-capped
     * (single extension ≤ maxRenewMinutes, total lease ≤ maxTotalHours from start).
     */
    @Transactional
    public TaskInstanceView renew(UUID instanceId, String userId, Integer requestedMinutes) {
        TaskInstanceEntity instance = loadOwned(instanceId, userId);
        if (!TaskInstanceStatus.RUNNING.name().equals(instance.getStatus())) {
            throw ApiException.conflict("Only RUNNING instances can renew lease",
                    Map.of("currentStatus", instance.getStatus()));
        }
        long minutes = Math.min(requestedMinutes == null ? 30 : requestedMinutes, maxRenewMinutes);
        if (minutes <= 0) {
            throw ApiException.badRequest("LEASE_RENEW_INVALID", "minutes must be positive");
        }
        Instant base = instance.getExpiresAt() != null && instance.getExpiresAt().isAfter(Instant.now())
                ? instance.getExpiresAt() : Instant.now();
        Instant newExpires = base.plus(Duration.ofMinutes(minutes));
        if (instance.getStartedAt() != null) {
            Instant cap = instance.getStartedAt().plus(maxTotalLease);
            if (!cap.isAfter(Instant.now())) {
                throw ApiException.conflict("Lease reached platform total cap",
                        Map.of("maxTotalHours", maxTotalLease.toHours()));
            }
            newExpires = newExpires.isAfter(cap) ? cap : newExpires;
        }
        instance.extendLease(newExpires);
        // 续出预警窗口则允许再次预警
        instance.setLeaseWarningSent(!newExpires.isAfter(Instant.now().plus(leaseWarnBefore)));
        instances.save(instance);
        sandboxCoordinator.extendLease(instanceId, newExpires);
        events.publish("task_instance", instanceId, "lease-renewed",
                Map.of("expiresAt", newExpires.toString()));
        activity.record(instance.getTenantId(), instanceId, userId, null, "sandbox.renewed",
                ActivityRecorder.SOURCE_LIFECYCLE, ActivityRecorder.TRUST_PLATFORM,
                Map.of("expiresAt", newExpires.toString()));
        return getView(instanceId, userId);
    }

    TaskInstanceEntity loadOwned(UUID instanceId, String userId) {
        TaskInstanceEntity instance = instances.findById(instanceId)
                .orElseThrow(() -> ApiException.notFound("TASK_STATE_NOT_FOUND", "Instance not found: " + instanceId));
        if (userId != null && !instance.getUserId().equals(userId)) {
            throw ApiException.notFound("TASK_STATE_NOT_FOUND", "Instance not found: " + instanceId);
        }
        assertTenantVisible(instance);
        return instance;
    }

    /**
     * ADR-003 §9.3：资源行 tenant_id 必须等于当前工作空间（平台管理员跨租户管理豁免）。
     * 匿名/异步线程无 TenantContext 时跳过（异步路径的租户来自持久化行本身）。
     */
    public static void assertTenantVisible(TaskInstanceEntity instance) {
        var ctx = com.example.devsim.tenant.application.TenantContext.current();
        if (ctx != null && !ctx.owns(instance.getTenantId())) {
            throw ApiException.notFound("TASK_STATE_NOT_FOUND", "Instance not found: " + instance.getId());
        }
    }

    /** ADR-003 §10：release 可见性 = 平台公共任务 或 当前租户任务。 */
    private void assertReleaseVisible(TaskReleaseEntity release) {
        var ctx = com.example.devsim.tenant.application.TenantContext.require();
        if (!ctx.isPlatformAdmin() && !ctx.tenantId().equals(release.getTenantId())
                && !platformTenantId().equals(release.getTenantId())) {
            throw ApiException.notFound("TASK_DEF_NOT_FOUND", "Release not found: " + release.getId());
        }
    }

    private java.util.UUID platformTenantId() {
        return tenantService.platformTenantId();
    }

    void transition(TaskInstanceEntity instance, TaskInstanceStatus to) {
        TaskInstanceStatus from = TaskInstanceStatus.valueOf(instance.getStatus());
        try {
            TaskInstanceStateMachine.assertTransition(from, to);
        } catch (TaskInstanceStateMachine.IllegalStateTransitionException e) {
            throw ApiException.conflict(e.getMessage(), Map.of("currentStatus", from.name()));
        }
        instance.transitionTo(to.name());
        instances.save(instance);
    }

    public record StepView(String stepId, String title, String objective, String instructions,
                           List<String> dependsOn, boolean optional, String status, int attemptCount,
                           CheckSummary latestCheck) {
    }

    public record CheckSummary(UUID executionId, String checkKey, String status, String summary,
                               java.time.Instant endedAt) {
    }

    public record TaskInstanceView(UUID instanceId, String userId, UUID releaseId,
                                   String taskKey, String taskTitle, String taskVersion,
                                   String status, String sandboxStatus,
                                   java.time.Instant startedAt, java.time.Instant completedAt,
                                   java.time.Instant expiresAt, List<StepView> steps, String usagePurpose, UUID assignmentId) {
        public TaskInstanceView(UUID instanceId, String userId, UUID releaseId, String taskKey, String taskTitle,
                                String taskVersion, String status, String sandboxStatus, Instant startedAt,
                                Instant completedAt, Instant expiresAt, List<StepView> steps) {
            this(instanceId,userId,releaseId,taskKey,taskTitle,taskVersion,status,sandboxStatus,startedAt,completedAt,expiresAt,steps,"PERSONAL_PRACTICE",null);
        }
    }
}
