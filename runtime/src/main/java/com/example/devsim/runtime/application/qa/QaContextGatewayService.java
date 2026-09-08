package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.application.qa.QaScopedTokenService.QaScope;
import com.example.devsim.runtime.infrastructure.QaToolAuditEntity;
import com.example.devsim.runtime.infrastructure.QaToolAuditRepository;
import com.example.devsim.runtime.infrastructure.StepInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.application.TaskCatalogService;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Context Gateway 工具分发（ADR-002 D4/P3）：sidecar 的三只读工具。
 * 实例身份只从 scoped token 的 scope 来（QaScopedTokenFilter 解析），
 * 永不读请求体里的任何身份字段。每次调用一次短事务：读 + qa_tool_audit
 * 落库（ALLOW/DENY 都记）+ tool-summary 事件入轮次缓冲——audit↔event 原子一致。
 */
@Service
@Profile("!cli")
public class QaContextGatewayService {

    public static final String TOOL_TASK_CONTEXT = "get_task_context";
    public static final String TOOL_RECENT_OPERATIONS = "get_recent_operations";
    public static final String TOOL_CHECK_EVIDENCE = "get_check_evidence";
    private static final Set<String> TOOLS = Set.of(
            TOOL_TASK_CONTEXT, TOOL_RECENT_OPERATIONS, TOOL_CHECK_EVIDENCE);

    private final TaskInstanceRepository instances;
    private final TaskReleaseRepository releases;
    private final TaskCatalogService catalog;
    private final QaContextReadService readService;
    private final QaToolAuditRepository audit;
    private final QaTurnEventRegistry events;
    private final ObjectMapper mapper;

    public QaContextGatewayService(TaskInstanceRepository instances, TaskReleaseRepository releases,
                                   TaskCatalogService catalog, QaContextReadService readService,
                                   QaToolAuditRepository audit, QaTurnEventRegistry events,
                                   ObjectMapper mapper) {
        this.instances = instances;
        this.releases = releases;
        this.catalog = catalog;
        this.readService = readService;
        this.audit = audit;
        this.events = events;
        this.mapper = mapper;
    }

    @Transactional
    public Map<String, Object> callTool(QaScope scope, String tool, Map<String, Object> args) {
        long startedNanos = System.nanoTime();
        try {
            if (!TOOLS.contains(tool)) {
                throw ApiException.badRequest("QA_TOOL_UNKNOWN", "Unknown tool: " + tool);
            }
            TaskInstanceEntity instance = instances.findById(scope.taskInstanceId()).orElseThrow();
            Map<String, Object> result = dispatch(instance, tool, args == null ? Map.of() : args);
            recordAudit(scope, tool, args, "ALLOW", result, startedNanos);
            return result;
        } catch (RuntimeException e) {
            recordAudit(scope, tool, args, "DENY", null, startedNanos);
            throw e;
        }
    }

    private Map<String, Object> dispatch(TaskInstanceEntity instance, String tool, Map<String, Object> args) {
        UUID instanceId = instance.getId();
        List<StepInstanceEntity> stepInstances = readService.stepsOf(instanceId);
        switch (tool) {
            case TOOL_TASK_CONTEXT -> {
                TaskReleaseEntity release = releases.findById(instance.getReleaseId()).orElseThrow();
                TaskDefinition definition = catalog.loadDefinition(release);
                QaContextReadService.PolicyContext policyContext =
                        new QaContextReadService.PolicyContext(release.getDigest(), definition.assistance());
                QaContextReadService.StepSelection selection =
                        readService.selectStep(instanceId, definition, stepInstances, null);
                Map<String, Object> node = new LinkedHashMap<>();
                node.put("task", readService.taskNode(instance, release, definition));
                node.put("steps", readService.stepListNode(definition, stepInstances, policyContext));
                node.put("currentStep", selection.step() == null ? null : readService.stepNode(
                        selection.step(), definition, selection.source(),
                        readService.policyFor(policyContext, definition.steps().stream()
                                .filter(s -> s.id().equals(selection.step().getStepKey()))
                                .findFirst().orElse(null), selection.step())));
                node.put("nextStep", readService.nextStepNode(definition, stepInstances, selection.step()));
                return node;
            }
            case TOOL_RECENT_OPERATIONS -> {
                long afterCursor = longArg(args, "afterCursor", 0);
                int limit = (int) Math.min(longArg(args, "limit", QaContextReadService.ACTIVITY_WINDOW),
                        QaContextReadService.ACTIVITY_WINDOW);
                QaContextReadService.ActivityWindow window =
                        readService.activityWindow(instanceId, afterCursor);
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> eventsNode =
                        (List<Map<String, Object>>) window.node().get("events");
                Map<String, Object> node = new LinkedHashMap<>(window.node());
                node.put("events", eventsNode.stream().limit(Math.max(limit, 0)).toList());
                return node;
            }
            case TOOL_CHECK_EVIDENCE -> {
                String stepKey = stringArg(args, "stepKey");
                boolean latestOnly = !"false".equals(String.valueOf(args.get("latestOnly")));
                Map<String, Object> node = new LinkedHashMap<>();
                node.put("checks", stepKey == null
                        ? readService.recentChecksNode(instanceId, stepInstances)
                        : readService.checkEvidenceNode(instanceId, stepKey, latestOnly));
                return node;
            }
            default -> throw ApiException.badRequest("QA_TOOL_UNKNOWN", "Unknown tool: " + tool);
        }
    }

    private void recordAudit(QaScope scope, String tool, Map<String, Object> args,
                             String decision, Map<String, Object> result, long startedNanos) {
        long latencyMs = (System.nanoTime() - startedNanos) / 1_000_000;
        String stepKey = args == null ? null : stringArg(args, "stepKey");
        String resourceScope = "instance:" + scope.taskInstanceId()
                + (stepKey == null ? "" : " step:" + stepKey);
        Integer resultSize = result == null ? null : writeJson(result).length();
        audit.save(new QaToolAuditEntity(UUID.randomUUID(), scope.tenantId(), scope.turnId(), tool,
                QaScopedTokenService.sha256(writeJson(args == null ? Map.of() : args)),
                resourceScope, resultSize, decision, latencyMs));
        // tool-summary 事件与审计行同刻产生（audit↔event 原子一致）
        events.toolSummary(scope.turnId(), tool, decision, resourceScope, resultSize);
    }

    private static long longArg(Map<String, Object> args, String key, long defaultValue) {
        Object v = args.get(key);
        if (v instanceof Number n) {
            return n.longValue();
        }
        if (v instanceof String s) {
            try {
                return Long.parseLong(s);
            } catch (NumberFormatException e) {
                return defaultValue;
            }
        }
        return defaultValue;
    }

    private static String stringArg(Map<String, Object> args, String key) {
        Object v = args.get(key);
        return v instanceof String s && !s.isBlank() ? s : null;
    }

    private String writeJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            return "{}";
        }
    }
}
