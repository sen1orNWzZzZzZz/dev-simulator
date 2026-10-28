package com.example.devsim.task.application;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.domain.ConditionNode;
import com.example.devsim.task.domain.StepDefinition;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.task.domain.TaskReleaseStateMachine;
import com.example.devsim.task.domain.TaskReleaseStateMachine.Status;
import com.example.devsim.task.infrastructure.TaskDefinitionEntity;
import com.example.devsim.task.infrastructure.TaskDefinitionRepository;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.example.devsim.task.infrastructure.TaskReviewEntity;
import com.example.devsim.task.infrastructure.TaskReviewRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Review workflow (docs §9.1): submit runs the layered validation as the M2 stand-in
 * for the author test suite (in-sandbox test console is a TODO); approve publishes an
 * immutable release; reject requires a reason. Every action lands in task_review for audit.
 * All transitions go through TaskReleaseStateMachine inside one transaction.
 */
@Service
@Profile("!cli")
public class TaskReviewService {

    private final TaskReleaseRepository releases;
    private final TaskDefinitionRepository definitions;
    private final TaskReviewRepository reviews;
    private final TaskPackageValidator validator;
    private final TaskCatalogService catalog;
    private final ReleaseArtifactStore artifactStore;
    private final com.example.devsim.tenant.application.TenantService tenantService;
    private final ObjectMapper objectMapper;
    private final com.example.devsim.verification.application.AuthorVerificationService verification;

    public TaskReviewService(TaskReleaseRepository releases, TaskDefinitionRepository definitions,
                             TaskReviewRepository reviews, TaskPackageValidator validator,
                             TaskCatalogService catalog, ReleaseArtifactStore artifactStore,
                             com.example.devsim.tenant.application.TenantService tenantService,
                             ObjectMapper objectMapper, com.example.devsim.verification.application.AuthorVerificationService verification) {
        this.releases = releases;
        this.definitions = definitions;
        this.reviews = reviews;
        this.validator = validator;
        this.catalog = catalog;
        this.artifactStore = artifactStore;
        this.tenantService = tenantService;
        this.objectMapper = objectMapper;
        this.verification = verification;
    }

    /** Author submits a DRAFT candidate: VALIDATING → (auto validation) → TESTED or REJECTED. */
    @Transactional
    public ReleaseView submit(UUID releaseId, String actor) {
        TaskReleaseEntity release = loadRelease(releaseId);
        requireMutableScope(release);
        verification.requirePassed(release);
        TaskDefinitionEntity definition = loadDefinition(release);
        transition(release, Status.VALIDATING);
        definition.setStatus("VALIDATING");
        definitions.save(definition);
        record(release, "SUBMIT", actor, Status.DRAFT.name(), Status.VALIDATING.name(), null, null);

        ValidationReport report = runValidation(release, definition);
        String reportJson = toJson(report);
        if (report.isValid()) {
            transition(release, Status.TESTED);
            definition.setStatus("TESTED");
            record(release, "AUTO_TEST_PASS", "system", Status.VALIDATING.name(), Status.TESTED.name(),
                    null, reportJson);
        } else {
            transition(release, Status.REJECTED);
            definition.setStatus("REJECTED");
            record(release, "AUTO_TEST_FAIL", "system", Status.VALIDATING.name(), Status.REJECTED.name(),
                    report.issues().size() + " issue(s)", reportJson);
        }
        definitions.save(definition);
        return toView(release);
    }

    /** Reviewer approves a TESTED candidate: the release becomes immutable PUBLISHED. */
    @Transactional
    public ReleaseView approve(UUID releaseId, String actor) {
        TaskReleaseEntity release = loadRelease(releaseId);
        requireMutableScope(release);
        verification.requirePassed(release);
        TaskDefinitionEntity definition = loadDefinition(release);
        transition(release, Status.PUBLISHED);
        release.markPublished();
        definition.markPublished(release.getVersion());
        definitions.save(definition);
        record(release, "APPROVE", actor, Status.TESTED.name(), Status.PUBLISHED.name(), null, null);
        return toView(release);
    }

    /** Reviewer rejects; a non-blank reason is mandatory (docs: 驳回需填写理由). */
    @Transactional
    public ReleaseView reject(UUID releaseId, String actor, String reason) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.badRequest("TASK_REVIEW_REASON_REQUIRED", "Reject requires a reason");
        }
        TaskReleaseEntity release = loadRelease(releaseId);
        requireMutableScope(release);
        TaskDefinitionEntity definition = loadDefinition(release);
        String from = release.getStatus();
        transition(release, Status.REJECTED);
        definition.setStatus("REJECTED");
        definitions.save(definition);
        record(release, "REJECT", actor, from, Status.REJECTED.name(), reason, null);
        return toView(release);
    }

    /** Deprecate a published task: history instances keep running, no new starts by default. */
    @Transactional
    public void deprecate(String taskKey, String actor) {
        TaskDefinitionEntity definition = resolveDefinition(taskKey);
        requireMutableScope(definition);
        if (!"PUBLISHED".equals(definition.getStatus())) {
            throw ApiException.conflict("Only PUBLISHED tasks can be deprecated",
                    Map.of("currentStatus", definition.getStatus()));
        }
        for (TaskReleaseEntity release : releases.findByTaskDefinitionIdOrderByCreatedAtDesc(definition.getId())) {
            if ("PUBLISHED".equals(release.getStatus())) {
                transition(release, Status.DEPRECATED);
                record(release, "DEPRECATE", actor, Status.PUBLISHED.name(), Status.DEPRECATED.name(), null, null);
            }
        }
        definition.setStatus("DEPRECATED");
        definitions.save(definition);
    }

    /** Archive a deprecated task: read-only audit state. */
    @Transactional
    public void archive(String taskKey, String actor) {
        TaskDefinitionEntity definition = resolveDefinition(taskKey);
        requireMutableScope(definition);
        if (!"DEPRECATED".equals(definition.getStatus())) {
            throw ApiException.conflict("Only DEPRECATED tasks can be archived",
                    Map.of("currentStatus", definition.getStatus()));
        }
        for (TaskReleaseEntity release : releases.findByTaskDefinitionIdOrderByCreatedAtDesc(definition.getId())) {
            if ("DEPRECATED".equals(release.getStatus())) {
                transition(release, Status.ARCHIVED);
                record(release, "ARCHIVE", actor, Status.DEPRECATED.name(), Status.ARCHIVED.name(), null, null);
            }
        }
        definition.setStatus("ARCHIVED");
        definitions.save(definition);
    }

    /** Reviewer workbench data: candidate vs previous published release (docs §3.3.4). */
    @Transactional(readOnly = true)
    public ReviewDetail reviewDetail(UUID releaseId) {
        TaskReleaseEntity candidate = loadRelease(releaseId);
        TaskDefinitionEntity definition = loadDefinition(candidate);
        TaskReleaseEntity previous = releases
                .findByTaskDefinitionIdOrderByCreatedAtDesc(definition.getId()).stream()
                .filter(r -> !r.getId().equals(candidate.getId()))
                .filter(r -> "PUBLISHED".equals(r.getStatus()) || "DEPRECATED".equals(r.getStatus()))
                .findFirst()
                .orElse(null);

        TaskDefinition candidateDef = bind(candidate);
        TaskDefinition previousDef = previous == null ? null : bind(previous);
        CapabilityDiff diff = diff(previousDef, candidateDef);
        List<String> risks = riskFlags(candidateDef);

        String latestReport = reviews.findByReleaseIdOrderByCreatedAtAsc(releaseId).stream()
                .filter(r -> r.getAction().startsWith("AUTO_TEST_") && r.getReportJson() != null)
                .reduce((first, second) -> second)
                .map(TaskReviewEntity::getReportJson)
                .orElse(null);

        List<ReviewRecord> records = reviews.findByReleaseIdOrderByCreatedAtAsc(releaseId).stream()
                .map(r -> new ReviewRecord(r.getAction(), r.getActor(), r.getFromStatus(), r.getToStatus(),
                        r.getComment(), r.getCreatedAt().toString()))
                .toList();

        return new ReviewDetail(
                toView(candidate),
                definition.getTaskKey(),
                candidate.getDefinitionJson(),
                previous == null ? null : toView(previous),
                previous == null ? null : previous.getDefinitionJson(),
                diff, risks, latestReport, records);
    }

    public List<DefinitionView> listDefinitions() {
        return definitions.findByTenantIdIn(visibleTenantIds()).stream()
                .map(d -> new DefinitionView(d.getTaskKey(), d.getTitle(), d.getStatus(),
                        d.getLatestVersion(), d.getUpdatedAt().toString()))
                .toList();
    }

    public List<ReleaseView> listReleases(String taskKey) {
        TaskDefinitionEntity definition = resolveDefinition(taskKey);
        return releases.findByTaskDefinitionIdOrderByCreatedAtDesc(definition.getId()).stream()
                .map(this::toView)
                .toList();
    }

    /** ADR-003：taskKey 解析顺序 = 当前租户优先，其次平台公共任务。 */
    private TaskDefinitionEntity resolveDefinition(String taskKey) {
        var ctx = com.example.devsim.tenant.application.TenantContext.require();
        return definitions.findByTenantIdAndTaskKey(ctx.tenantId(), taskKey)
                .or(() -> definitions.findByTenantIdAndTaskKey(platformTenantId(), taskKey))
                .orElseThrow(() -> ApiException.notFound("TASK_DEF_NOT_FOUND", "Task not found: " + taskKey));
    }

    private List<UUID> visibleTenantIds() {
        var ctx = com.example.devsim.tenant.application.TenantContext.require();
        UUID platform = platformTenantId();
        return ctx.tenantId().equals(platform) ? List.of(platform) : List.of(platform, ctx.tenantId());
    }

    private UUID platformTenantId() {
        return tenantService.platformTenantId();
    }

    // ---- internals ----

    private ValidationReport runValidation(TaskReleaseEntity release, TaskDefinitionEntity definition) {
        // BE-003：优先对 artifact store 的只读快照跑复检（发布内容以快照为准，
        // 作者源目录的后续修改不影响评审结论）；历史 release 回退到登记目录，
        // 目录不在则退化为固化快照的 YAML 校验。
        java.nio.file.Path snapshot = artifactStore.snapshotPathOf(release);
        if (snapshot != null && Files.isRegularFile(snapshot.resolve("task.yaml"))) {
            return validator.validatePackage(snapshot);
        }
        String packageDir = definition.getPackageDir();
        if (packageDir != null && Files.isRegularFile(Path.of(packageDir).resolve("task.yaml"))) {
            return validator.validatePackage(Path.of(packageDir));
        }
        return validator.validateYaml(release.getDefinitionJson());
    }

    private void transition(TaskReleaseEntity release, Status to) {
        Status from = Status.valueOf(release.getStatus());
        try {
            TaskReleaseStateMachine.assertTransition(from, to);
        } catch (TaskReleaseStateMachine.IllegalTransitionException e) {
            throw ApiException.conflict(e.getMessage(), Map.of("currentStatus", from.name()));
        }
        release.setStatus(to.name());
        releases.save(release);
    }

    private void record(TaskReleaseEntity release, String action, String actor,
                        String from, String to, String comment, String reportJson) {
        reviews.save(new TaskReviewEntity(UUID.randomUUID(), release.getTenantId(), release.getId(),
                action, actor, from, to, comment, reportJson));
    }

    private TaskReleaseEntity loadRelease(UUID releaseId) {
        TaskReleaseEntity release = releases.findById(releaseId)
                .orElseThrow(() -> ApiException.notFound("TASK_DEF_NOT_FOUND", "Release not found: " + releaseId));
        // ADR-003：评审操作不得跨租户（平台公共任务对所有工作空间可见）
        var ctx = com.example.devsim.tenant.application.TenantContext.require();
        if (!ctx.isPlatformAdmin() && !ctx.tenantId().equals(release.getTenantId())
                && !platformTenantId().equals(release.getTenantId())) {
            throw ApiException.notFound("TASK_DEF_NOT_FOUND", "Release not found: " + releaseId);
        }
        return release;
    }

    /**
     * Epic 0 权限底座：平台公共 release/definition 只读共享——普通租户成员不得
     * 提交评审/批准/驳回/弃用/归档平台内容（写操作仅限平台管理员或属主租户）。
     */
    private void requireMutableScope(TaskReleaseEntity release) {
        var ctx = com.example.devsim.tenant.application.TenantContext.require();
        if (!ctx.isPlatformAdmin() && !ctx.tenantId().equals(release.getTenantId())) {
            throw new ApiException("RELEASE_PLATFORM_READ_ONLY", org.springframework.http.HttpStatus.FORBIDDEN,
                    "Platform-shared releases are read-only for tenant members", null);
        }
    }

    private void requireMutableScope(TaskDefinitionEntity definition) {
        var ctx = com.example.devsim.tenant.application.TenantContext.require();
        if (!ctx.isPlatformAdmin() && !ctx.tenantId().equals(definition.getTenantId())) {
            throw new ApiException("RELEASE_PLATFORM_READ_ONLY", org.springframework.http.HttpStatus.FORBIDDEN,
                    "Platform-shared tasks are read-only for tenant members", null);
        }
    }

    private TaskDefinitionEntity loadDefinition(TaskReleaseEntity release) {
        return definitions.findById(release.getTaskDefinitionId())
                .orElseThrow(() -> ApiException.notFound("TASK_DEF_NOT_FOUND", "Definition missing for release"));
    }

    private TaskDefinition bind(TaskReleaseEntity release) {
        return catalog.loadDefinition(release);
    }

    private String toJson(ValidationReport report) {
        try {
            return objectMapper.writeValueAsString(report);
        } catch (IOException e) {
            return null;
        }
    }

    /** Checker / environment / observability diff between two bound definitions. */
    static CapabilityDiff diff(TaskDefinition previous, TaskDefinition candidate) {
        List<CheckerChange> checkerChanges = new ArrayList<>();
        Map<String, String> prevChecks = checkerMap(previous);
        Map<String, String> candChecks = checkerMap(candidate);
        for (var e : candChecks.entrySet()) {
            String prev = prevChecks.get(e.getKey());
            if (prev == null) {
                checkerChanges.add(new CheckerChange(e.getKey(), "ADDED", null, e.getValue()));
            } else if (!prev.equals(e.getValue())) {
                checkerChanges.add(new CheckerChange(e.getKey(), "CHANGED", prev, e.getValue()));
            }
        }
        for (var e : prevChecks.entrySet()) {
            if (!candChecks.containsKey(e.getKey())) {
                checkerChanges.add(new CheckerChange(e.getKey(), "REMOVED", e.getValue(), null));
            }
        }

        List<FieldChange> envChanges = new ArrayList<>();
        if (previous == null) {
            envChanges.add(new FieldChange("baseline", null, "首次发布，无历史版本"));
        } else {
            compareEnv(envChanges, "sandbox.image", previous, candidate, d -> d.environment().sandbox().image());
            compareEnv(envChanges, "sandbox.cpu", previous, candidate, d -> d.environment().sandbox().cpu());
            compareEnv(envChanges, "sandbox.memory", previous, candidate, d -> d.environment().sandbox().memory());
            compareEnv(envChanges, "sandbox.timeout", previous, candidate, d -> d.environment().sandbox().timeout());
            compareEnv(envChanges, "network.outbound", previous, candidate,
                    d -> d.environment().network() == null ? "none" : d.environment().network().outbound());
            compareEnv(envChanges, "network.allowDomains", previous, candidate,
                    d -> d.environment().network() == null ? "[]"
                            : String.valueOf(d.environment().network().allowDomains()));
            compareEnv(envChanges, "observability.enabled", previous, candidate,
                    d -> String.valueOf(d.observability() != null && d.observability().enabled()));
        }
        return new CapabilityDiff(checkerChanges, envChanges);
    }

    /** checkId@stepId → checker type，条件树里所有 Run 节点。 */
    private static Map<String, String> checkerMap(TaskDefinition def) {
        Map<String, String> map = new LinkedHashMap<>();
        if (def == null || def.steps() == null) {
            return map;
        }
        for (StepDefinition step : def.steps()) {
            collectChecks(step.id(), step.completion(), map);
        }
        return map;
    }

    private static void collectChecks(String stepId, ConditionNode node, Map<String, String> out) {
        if (node == null) {
            return;
        }
        switch (node) {
            case ConditionNode.Run run -> out.put(run.check().id() + "@" + stepId, run.check().type());
            case ConditionNode.All all -> all.children().forEach(c -> collectChecks(stepId, c, out));
            case ConditionNode.Any any -> any.children().forEach(c -> collectChecks(stepId, c, out));
            case ConditionNode.Not not -> collectChecks(stepId, not.child(), out);
        }
    }

    private static void compareEnv(List<FieldChange> out, String field, TaskDefinition prev, TaskDefinition cand,
                                   java.util.function.Function<TaskDefinition, String> getter) {
        String from = prev == null ? null : getter.apply(prev);
        String to = cand == null ? null : getter.apply(cand);
        if (!Objects.equals(from, to)) {
            out.add(new FieldChange(field, from, to));
        }
    }

    /** Deterministic security-risk flags for the review panel (docs §3.3.4). */
    static List<String> riskFlags(TaskDefinition def) {
        List<String> risks = new ArrayList<>();
        var env = def.environment();
        if (env.network() != null && env.network().outbound() != null
                && !"none".equalsIgnoreCase(env.network().outbound())) {
            risks.add("声明了出站网络 " + env.network().outbound()
                    + "（restricted 白名单尚未落地，M2 按开放处理）");
        }
        if (env.sandbox().image() != null && !env.sandbox().image().startsWith("simulator/")) {
            risks.add("非平台构建镜像: " + env.sandbox().image());
        }
        return risks;
    }

    private ReleaseView toView(TaskReleaseEntity r) {
        return new ReleaseView(r.getId(), r.getVersion(), r.getStatus(), r.getDigest(),
                r.getPublishedAt() == null ? null : r.getPublishedAt().toString(), r.getTaskDefinitionId(),
                allowedActions(r.getStatus()));
    }

    /**
     * Epic 0：状态机由后端单一权威输出——前端只渲染 allowedActions，
     * 不得自行复制发布规则（VALIDATING 不暴露任何决策动作）。
     */
    static List<String> allowedActions(String status) {
        return switch (Status.valueOf(status)) {
            case DRAFT, REJECTED -> List.of("SUBMIT");
            case TESTED -> List.of("APPROVE", "REJECT");
            case VALIDATING, PUBLISHED, DEPRECATED, ARCHIVED -> List.of();
        };
    }

    public record ReleaseView(UUID releaseId, String version, String status, String digest,
                              String publishedAt, UUID taskDefinitionId, List<String> allowedActions) {
    }

    public record DefinitionView(String taskKey, String title, String status,
                                 String latestVersion, String updatedAt) {
    }

    public record CheckerChange(String checkRef, String kind, String fromType, String toType) {
    }

    public record FieldChange(String field, String from, String to) {
    }

    public record CapabilityDiff(List<CheckerChange> checkerChanges, List<FieldChange> envChanges) {
    }

    public record ReviewRecord(String action, String actor, String fromStatus, String toStatus,
                               String comment, String createdAt) {
    }

    public record ReviewDetail(ReleaseView release, String taskKey, String candidateYaml,
                               ReleaseView previousRelease, String previousYaml,
                               CapabilityDiff capabilityDiff, List<String> risks,
                               String latestReportJson, List<ReviewRecord> records) {
    }
}
