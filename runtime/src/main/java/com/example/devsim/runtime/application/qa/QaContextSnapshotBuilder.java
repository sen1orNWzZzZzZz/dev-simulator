package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.domain.StepStatus;
import com.example.devsim.runtime.infrastructure.CheckExecutionEntity;
import com.example.devsim.runtime.infrastructure.CheckExecutionRepository;
import com.example.devsim.runtime.infrastructure.QaSessionEntity;
import com.example.devsim.runtime.infrastructure.StepInstanceEntity;
import com.example.devsim.runtime.infrastructure.StepInstanceRepository;
import com.example.devsim.runtime.infrastructure.TaskActivityEventEntity;
import com.example.devsim.runtime.infrastructure.TaskActivityEventRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.application.TaskCatalogService;
import com.example.devsim.task.domain.StepDefinition;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * QaContextSnapshot v1 构建器（ADR-002 D6）：每轮答疑前对"Agent 能看到什么"
 * 做一次不可变快照，json + sha256 一并返回（hash 落 qa_turn 作审计证据，D8）。
 *
 * 事务外调用（各仓储方法自身只读短事务）。快照 map 逐层用 LinkedHashMap 构建
 * ——Jackson 不保证 HashMap 键序，hash 必须确定性（单测断言同输入两次相等）。
 *
 * 数据边界：只用 check_execution 行字段（status/summary），不碰 evidence payload
 * （sensitivity 过滤逻辑不绕过也不复制）；活动事件窗口从会话上次消费游标起，
 * ≤50 条（取 51 判 truncated，省一次 count）。
 */
@Component
@Profile("!cli")
public class QaContextSnapshotBuilder {

    public static final String SPEC_VERSION = "devsim.qa-context/v1";
    private static final int ACTIVITY_WINDOW = 50;

    private final StepInstanceRepository steps;
    private final CheckExecutionRepository checkExecutions;
    private final TaskActivityEventRepository activityEvents;
    private final TaskReleaseRepository releases;
    private final TaskCatalogService catalog;
    private final ObjectMapper mapper;

    public QaContextSnapshotBuilder(StepInstanceRepository steps, CheckExecutionRepository checkExecutions,
                                    TaskActivityEventRepository activityEvents, TaskReleaseRepository releases,
                                    TaskCatalogService catalog, ObjectMapper mapper) {
        this.steps = steps;
        this.checkExecutions = checkExecutions;
        this.activityEvents = activityEvents;
        this.releases = releases;
        this.catalog = catalog;
        this.mapper = mapper;
    }

    /**
     * @param explicitStepKey 前端显式指定步骤（优先）；null 则按优先级推断
     */
    public BuiltSnapshot build(TaskInstanceEntity instance, QaSessionEntity session, String explicitStepKey) {
        TaskReleaseEntity release = releases.findById(instance.getReleaseId()).orElseThrow();
        TaskDefinition definition = catalog.loadDefinition(release);
        List<StepInstanceEntity> stepInstances = steps.findByTaskInstanceId(instance.getId());
        Map<UUID, StepInstanceEntity> stepsById = new LinkedHashMap<>();
        for (StepInstanceEntity s : stepInstances) {
            stepsById.put(s.getId(), s);
        }

        StepSelection selection = selectStep(instance.getId(), definition, stepInstances, explicitStepKey);

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("specVersion", SPEC_VERSION);
        snapshot.put("task", taskNode(instance, release, definition));
        snapshot.put("currentStep", selection.step() == null ? null : stepNode(selection, definition));
        snapshot.put("nextStep", nextStepNode(definition, stepInstances, selection));
        snapshot.put("recentChecks", recentChecksNode(instance.getId(), stepsById));
        ActivityWindow window = activityWindow(instance.getId(),
                session.getLastActivityCursor() == null ? 0 : session.getLastActivityCursor());
        snapshot.put("activity", window.node());
        snapshot.put("policy", policyNode());

        String json = writeJson(snapshot);
        List<Map<String, Object>> recentChecks = (List<Map<String, Object>>) snapshot.get("recentChecks");
        String latestCheckSummary = recentChecks.isEmpty()
                ? null : (String) recentChecks.get(0).get("summary");
        return new BuiltSnapshot(json, sha256(json), window.fromCursor(), window.toCursor(),
                window.truncated(), window.count(),
                selection.step() == null ? null : selection.step().getStepKey(), latestCheckSummary);
    }

    // ---- 当前步骤选择：显式 stepKey > IN_PROGRESS/CHECKING > AVAILABLE > last-failed ----

    private StepSelection selectStep(UUID instanceId, TaskDefinition definition,
                                     List<StepInstanceEntity> stepInstances, String explicitStepKey) {
        if (explicitStepKey != null) {
            StepInstanceEntity step = steps.findByTaskInstanceIdAndStepKey(instanceId, explicitStepKey)
                    .orElseThrow(() -> ApiException.badRequest("QA_STEP_UNKNOWN",
                            "Step " + explicitStepKey + " not in instance " + instanceId));
            return new StepSelection(step, "EXPLICIT");
        }
        for (StepInstanceEntity s : orderedByDefinition(definition, stepInstances)) {
            String status = s.getStatus();
            if (StepStatus.IN_PROGRESS.name().equals(status) || StepStatus.CHECKING.name().equals(status)) {
                return new StepSelection(s, "ACTIVE");
            }
        }
        for (StepInstanceEntity s : orderedByDefinition(definition, stepInstances)) {
            if (StepStatus.AVAILABLE.name().equals(s.getStatus())) {
                return new StepSelection(s, "AVAILABLE");
            }
        }
        // last-failed 推断：最新一条 FAILED 检查所属步骤
        for (CheckExecutionEntity e : checkExecutions.findByTaskInstanceIdOrderByStartedAtDesc(instanceId)) {
            if ("FAILED".equals(e.getStatus()) && e.getStepInstanceId() != null) {
                StepInstanceEntity s = stepInstances.stream()
                        .filter(x -> x.getId().equals(e.getStepInstanceId())).findFirst().orElse(null);
                if (s != null) {
                    return new StepSelection(s, "LAST_FAILED");
                }
            }
        }
        return new StepSelection(null, "NONE");
    }

    /** 按任务定义顺序排列步骤实例（定义里没有的排尾，防御性）。 */
    private List<StepInstanceEntity> orderedByDefinition(TaskDefinition definition,
                                                         List<StepInstanceEntity> stepInstances) {
        List<String> order = definition.steps().stream().map(StepDefinition::id).toList();
        List<StepInstanceEntity> ordered = new ArrayList<>(stepInstances);
        ordered.sort((a, b) -> Integer.compare(indexOf(order, a.getStepKey()), indexOf(order, b.getStepKey())));
        return ordered;
    }

    private static int indexOf(List<String> order, String stepKey) {
        int i = order.indexOf(stepKey);
        return i < 0 ? Integer.MAX_VALUE : i;
    }

    // ---- 快照节点（全部 LinkedHashMap 保序） ----

    private Map<String, Object> taskNode(TaskInstanceEntity instance, TaskReleaseEntity release,
                                         TaskDefinition definition) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("releaseId", release.getId().toString());
        task.put("digest", release.getDigest());
        task.put("title", definition.metadata().title());
        task.put("objectives", definition.learning() == null || definition.learning().objectives() == null
                ? List.of() : definition.learning().objectives());
        task.put("status", instance.getStatus());
        return task;
    }

    private Map<String, Object> stepNode(StepSelection selection, TaskDefinition definition) {
        StepInstanceEntity step = selection.step();
        StepDefinition def = definition.steps().stream()
                .filter(s -> s.id().equals(step.getStepKey())).findFirst().orElse(null);
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("stepKey", step.getStepKey());
        node.put("title", def == null ? step.getStepKey() : def.title());
        node.put("objective", def == null ? "" : def.objective());
        node.put("status", step.getStatus());
        node.put("attemptCount", step.getAttemptCount());
        node.put("selectionSource", selection.source());
        return node;
    }

    /** 当前步骤已过时给出下一步（AVAILABLE 的第一个，按定义顺序）。 */
    private Map<String, Object> nextStepNode(TaskDefinition definition, List<StepInstanceEntity> stepInstances,
                                             StepSelection selection) {
        if (selection.step() == null || !StepStatus.PASSED.name().equals(selection.step().getStatus())) {
            return null;
        }
        for (StepInstanceEntity s : orderedByDefinition(definition, stepInstances)) {
            if (StepStatus.AVAILABLE.name().equals(s.getStatus())) {
                String title = definition.steps().stream()
                        .filter(d -> d.id().equals(s.getStepKey())).findFirst()
                        .map(StepDefinition::title).orElse(s.getStepKey());
                Map<String, Object> node = new LinkedHashMap<>();
                node.put("stepKey", s.getStepKey());
                node.put("title", title);
                return node;
            }
        }
        return null;
    }

    /** 每步最新一条检查（按 startedAt 倒序去重），只取 status+summary 行字段。 */
    private List<Map<String, Object>> recentChecksNode(UUID instanceId,
                                                       Map<UUID, StepInstanceEntity> stepsById) {
        List<Map<String, Object>> recent = new ArrayList<>();
        LinkedHashSet<UUID> seen = new LinkedHashSet<>();
        for (CheckExecutionEntity e : checkExecutions.findByTaskInstanceIdOrderByStartedAtDesc(instanceId)) {
            if (e.getStepInstanceId() == null || !seen.add(e.getStepInstanceId())) {
                continue;
            }
            StepInstanceEntity step = stepsById.get(e.getStepInstanceId());
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("stepKey", step == null ? null : step.getStepKey());
            node.put("checkKey", e.getCheckKey());
            node.put("status", e.getStatus());
            node.put("summary", e.getSummary());
            node.put("startedAt", e.getStartedAt().toString());
            recent.add(node);
        }
        return recent;
    }

    /** 操作事件窗口：从会话上次消费游标起 ≤50 条（取 51 判 truncated）。 */
    private ActivityWindow activityWindow(UUID instanceId, long fromCursor) {
        List<TaskActivityEventEntity> fetched = activityEvents
                .findByTaskInstanceIdAndCursorGreaterThanOrderByCursorAsc(
                        instanceId, fromCursor, Limit.of(ACTIVITY_WINDOW + 1));
        boolean truncated = fetched.size() > ACTIVITY_WINDOW;
        List<TaskActivityEventEntity> events = truncated ? fetched.subList(0, ACTIVITY_WINDOW) : fetched;

        List<Map<String, Object>> nodes = new ArrayList<>();
        long toCursor = fromCursor;
        for (TaskActivityEventEntity e : events) {
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("cursor", e.getCursor());
            node.put("eventType", e.getEventType());
            node.put("stepKey", e.getStepKey());
            node.put("payload", parsePayload(e.getPayloadJson()));
            nodes.add(node);
            if (e.getCursor() != null) { // DB identity 生成；防御性判空（未持久化实体为 null）
                toCursor = e.getCursor();
            }
        }
        Map<String, Object> activity = new LinkedHashMap<>();
        activity.put("fromCursor", fromCursor);
        activity.put("toCursor", toCursor);
        activity.put("truncated", truncated);
        activity.put("events", nodes);
        return new ActivityWindow(activity, fromCursor, toCursor, truncated, nodes.size());
    }

    private Map<String, Object> policyNode() {
        Map<String, Object> policy = new LinkedHashMap<>();
        policy.put("mode", QaPolicy.MODE);
        policy.put("mayExecuteCommands", false);
        policy.put("maxHintLevel", QaPolicy.MAX_HINT_LEVEL);
        policy.put("policyVersion", QaPolicy.VERSION);
        return policy;
    }

    // ---- 序列化与 hash ----

    private JsonNode parsePayload(String payloadJson) {
        if (payloadJson == null) {
            return null;
        }
        try {
            return mapper.readTree(payloadJson);
        } catch (Exception e) {
            return null; // 畸形 payload 不阻断快照（UNTRUSTED 源兜底）
        }
    }

    private String writeJson(Map<String, Object> snapshot) {
        try {
            return mapper.writeValueAsString(snapshot);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize QaContextSnapshot", e);
        }
    }

    private static String sha256(String json) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(json.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private record StepSelection(StepInstanceEntity step, String source) {
    }

    private record ActivityWindow(Map<String, Object> node, long fromCursor, long toCursor,
                                  boolean truncated, int count) {
    }

    /**
     * @param latestCheckSummary 全实例最新一条检查的 summary（前端可解释性标签用）
     */
    public record BuiltSnapshot(String json, String sha256, long fromCursor, long toCursor,
                                boolean truncated, int activityCount, String currentStepKey,
                                String latestCheckSummary) {
    }
}
