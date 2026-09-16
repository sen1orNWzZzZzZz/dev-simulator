package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.domain.StepStatus;
import com.example.devsim.runtime.infrastructure.CheckExecutionEntity;
import com.example.devsim.runtime.infrastructure.CheckExecutionRepository;
import com.example.devsim.runtime.infrastructure.StepInstanceEntity;
import com.example.devsim.runtime.infrastructure.StepInstanceRepository;
import com.example.devsim.runtime.infrastructure.TaskActivityEventEntity;
import com.example.devsim.runtime.infrastructure.TaskActivityEventRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.domain.AssistancePolicy;
import com.example.devsim.task.domain.StepDefinition;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 答疑上下文的共享只读数据面（ADR-002 D4/D6）：QaContextSnapshotBuilder（每轮
 * 不可变快照）与 Context Gateway（sidecar 工具调用）复用同一份读取逻辑——
 * 数据边界只在这里定义一次：只用 check_execution 行字段（status/summary，
 * 不碰 evidence payload）、已脱敏的 activity 事件、PUBLIC 任务定义；
 * hints 暴露由 {@link QaPolicyService} 阶梯解析决定（P4 起替代硬编码白名单，
 * 默认配置下等价于原 conceptual/diagnostic 白名单）。
 *
 * 所有节点逐层 LinkedHashMap 构建（Jackson 不保证 HashMap 键序，
 * 快照 hash 必须确定性）。
 */
@Service
@Profile("!cli")
public class QaContextReadService {

    /** 工具/快照共用的活动窗口上限（RFC §11 recentOperationLimit 50）。 */
    public static final int ACTIVITY_WINDOW = 50;

    private final StepInstanceRepository steps;
    private final CheckExecutionRepository checkExecutions;
    private final TaskActivityEventRepository activityEvents;
    private final QaPolicyService policyService;
    private final ObjectMapper mapper;

    public QaContextReadService(StepInstanceRepository steps, CheckExecutionRepository checkExecutions,
                                TaskActivityEventRepository activityEvents, QaPolicyService policyService,
                                ObjectMapper mapper) {
        this.steps = steps;
        this.checkExecutions = checkExecutions;
        this.activityEvents = activityEvents;
        this.policyService = policyService;
        this.mapper = mapper;
    }

    /** 策略解析输入（release digest 为课程白名单键；assistance 为作者声明段）。 */
    public record PolicyContext(String releaseDigest, AssistancePolicy assistance) {
    }

    /** 逐步解析生效策略；startedAt 为 null（存量行/未参与）时 afterSeconds 按不满足处理。 */
    public QaPolicyService.EffectivePolicy policyFor(PolicyContext ctx, StepDefinition def,
                                                     StepInstanceEntity step) {
        long elapsed = step.getStartedAt() == null ? -1
                : java.time.Duration.between(step.getStartedAt(), java.time.Instant.now()).getSeconds();
        // BE-002：failedAttemptsGte / solution 门槛只吃终态 FAILED 的计数，
        // ERROR/TIMEOUT 等基础设施失败不得替学员"攒失败次数"。
        return policyService.resolve(ctx.releaseDigest(), ctx.assistance(), def,
                step.getFailedAttemptCount(), elapsed);
    }

    public List<StepInstanceEntity> stepsOf(UUID instanceId) {
        return steps.findByTaskInstanceId(instanceId);
    }

    // ---- 当前步骤选择：显式 stepKey > IN_PROGRESS/CHECKING > AVAILABLE > last-failed ----

    public StepSelection selectStep(UUID instanceId, TaskDefinition definition,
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
    public List<StepInstanceEntity> orderedByDefinition(TaskDefinition definition,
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

    // ---- 快照/工具节点 ----

    public Map<String, Object> taskNode(TaskInstanceEntity instance, TaskReleaseEntity release,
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

    /** 当前步骤节点：状态 + 生效提示级别 + 可暴露 hints（P4 策略消费点，RFC §8 allowedHintLevel）。 */
    public Map<String, Object> stepNode(StepInstanceEntity step, TaskDefinition definition,
                                        String selectionSource, QaPolicyService.EffectivePolicy policy) {
        StepDefinition def = definition.steps().stream()
                .filter(s -> s.id().equals(step.getStepKey())).findFirst().orElse(null);
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("stepKey", step.getStepKey());
        node.put("title", def == null ? step.getStepKey() : def.title());
        node.put("objective", def == null ? "" : def.objective());
        node.put("status", step.getStatus());
        node.put("attemptCount", step.getAttemptCount());
        node.put("failedAttemptCount", step.getFailedAttemptCount());
        node.put("selectionSource", selectionSource);
        node.put("allowedHintLevel", policy.maxLevel().yaml());
        node.put("hints", hintNodes(policy.eligibleHints()));
        return node;
    }

    private static List<Map<String, Object>> hintNodes(List<QaPolicyService.ResolvedHint> hints) {
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (QaPolicyService.ResolvedHint hint : hints) {
            Map<String, Object> h = new LinkedHashMap<>();
            h.put("id", hint.id());
            h.put("level", hint.level());
            h.put("content", hint.content());
            nodes.add(h);
        }
        return nodes;
    }

    /** get_task_context 的完整步骤列表：说明 + 状态 + 按策略生效的 hints。 */
    public List<Map<String, Object>> stepListNode(TaskDefinition definition,
                                                  List<StepInstanceEntity> stepInstances,
                                                  PolicyContext policyContext) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (StepInstanceEntity s : orderedByDefinition(definition, stepInstances)) {
            StepDefinition def = definition.steps().stream()
                    .filter(d -> d.id().equals(s.getStepKey())).findFirst().orElse(null);
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("stepKey", s.getStepKey());
            node.put("title", def == null ? s.getStepKey() : def.title());
            node.put("objective", def == null ? "" : def.objective());
            node.put("instructions", def == null ? "" : def.instructions());
            node.put("status", s.getStatus());
            node.put("attemptCount", s.getAttemptCount());
            node.put("failedAttemptCount", s.getFailedAttemptCount());
            QaPolicyService.EffectivePolicy policy = policyFor(policyContext, def, s);
            node.put("allowedHintLevel", policy.maxLevel().yaml());
            node.put("hints", hintNodes(policy.eligibleHints()));
            list.add(node);
        }
        return list;
    }

    /** 当前步骤已过时给出下一步（AVAILABLE 的第一个，按定义顺序）。 */
    public Map<String, Object> nextStepNode(TaskDefinition definition, List<StepInstanceEntity> stepInstances,
                                            StepInstanceEntity current) {
        if (current == null || !StepStatus.PASSED.name().equals(current.getStatus())) {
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
    public List<Map<String, Object>> recentChecksNode(UUID instanceId,
                                                      List<StepInstanceEntity> stepInstances) {
        Map<UUID, StepInstanceEntity> stepsById = new LinkedHashMap<>();
        for (StepInstanceEntity s : stepInstances) {
            stepsById.put(s.getId(), s);
        }
        List<Map<String, Object>> recent = new ArrayList<>();
        LinkedHashSet<UUID> seen = new LinkedHashSet<>();
        for (CheckExecutionEntity e : checkExecutions.findByTaskInstanceIdOrderByStartedAtDesc(instanceId)) {
            if (e.getStepInstanceId() == null || !seen.add(e.getStepInstanceId())) {
                continue;
            }
            recent.add(checkNode(e, stepsById.get(e.getStepInstanceId())));
        }
        return recent;
    }

    /** get_check_evidence：指定步骤的最新检查（latestOnly=true 默认；false 给全部历史行字段）。 */
    public List<Map<String, Object>> checkEvidenceNode(UUID instanceId, String stepKey, boolean latestOnly) {
        StepInstanceEntity step = steps.findByTaskInstanceIdAndStepKey(instanceId, stepKey)
                .orElseThrow(() -> ApiException.badRequest("QA_STEP_UNKNOWN",
                        "Step " + stepKey + " not in instance " + instanceId));
        List<CheckExecutionEntity> executions =
                checkExecutions.findByStepInstanceIdOrderByStartedAtDesc(step.getId());
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (CheckExecutionEntity e : executions) {
            nodes.add(checkNode(e, step));
            if (latestOnly) {
                break;
            }
        }
        return nodes;
    }

    private Map<String, Object> checkNode(CheckExecutionEntity e, StepInstanceEntity step) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("stepKey", step == null ? null : step.getStepKey());
        node.put("checkKey", e.getCheckKey());
        node.put("status", e.getStatus());
        node.put("summary", e.getSummary());
        node.put("startedAt", e.getStartedAt().toString());
        return node;
    }

    /** 操作事件窗口：fromCursor 起 ≤50 条（取 51 判 truncated，省一次 count）。 */
    public ActivityWindow activityWindow(UUID instanceId, long fromCursor) {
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

    private JsonNode parsePayload(String payloadJson) {
        if (payloadJson == null) {
            return null;
        }
        try {
            return mapper.readTree(payloadJson);
        } catch (Exception e) {
            return null; // 畸形 payload 不阻断读取（UNTRUSTED 源兜底）
        }
    }

    public record StepSelection(StepInstanceEntity step, String source) {
    }

    public record ActivityWindow(Map<String, Object> node, long fromCursor, long toCursor,
                                 boolean truncated, int count) {
    }
}
