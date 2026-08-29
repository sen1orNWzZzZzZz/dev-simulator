package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.infrastructure.QaSessionEntity;
import com.example.devsim.runtime.infrastructure.StepInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.task.application.TaskCatalogService;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * QaContextSnapshot v1 构建器（ADR-002 D6）：每轮答疑前对"Agent 能看到什么"
 * 做一次不可变快照，json + sha256 一并返回（hash 落 qa_turn 作审计证据，D8）。
 *
 * 事务外调用（各仓储方法自身只读短事务）。数据读取全部委托
 * {@link QaContextReadService}——快照与 Context Gateway 工具共享同一份
 * 数据边界；本类只负责组装 snapshot map 与确定性 hash（LinkedHashMap 逐层
 * 保序，Jackson 不保证 HashMap 键序；单测断言同输入两次相等）。
 */
@Component
@Profile("!cli")
public class QaContextSnapshotBuilder {

    public static final String SPEC_VERSION = "devsim.qa-context/v1";

    private final QaContextReadService readService;
    private final TaskReleaseRepository releases;
    private final TaskCatalogService catalog;
    private final ObjectMapper mapper;

    public QaContextSnapshotBuilder(QaContextReadService readService, TaskReleaseRepository releases,
                                    TaskCatalogService catalog, ObjectMapper mapper) {
        this.readService = readService;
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
        List<StepInstanceEntity> stepInstances = readService.stepsOf(instance.getId());

        QaContextReadService.StepSelection selection =
                readService.selectStep(instance.getId(), definition, stepInstances, explicitStepKey);

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("specVersion", SPEC_VERSION);
        snapshot.put("task", readService.taskNode(instance, release, definition));
        snapshot.put("currentStep", selection.step() == null
                ? null : readService.stepNode(selection.step(), definition, selection.source()));
        snapshot.put("nextStep", readService.nextStepNode(definition, stepInstances, selection.step()));
        List<Map<String, Object>> recentChecks =
                readService.recentChecksNode(instance.getId(), stepInstances);
        snapshot.put("recentChecks", recentChecks);
        QaContextReadService.ActivityWindow window = readService.activityWindow(instance.getId(),
                session.getLastActivityCursor() == null ? 0 : session.getLastActivityCursor());
        snapshot.put("activity", window.node());
        snapshot.put("policy", policyNode());

        String json = writeJson(snapshot);
        String latestCheckSummary = recentChecks.isEmpty()
                ? null : (String) recentChecks.get(0).get("summary");
        return new BuiltSnapshot(json, sha256(json), window.fromCursor(), window.toCursor(),
                window.truncated(), window.count(),
                selection.step() == null ? null : selection.step().getStepKey(), latestCheckSummary);
    }

    private Map<String, Object> policyNode() {
        Map<String, Object> policy = new LinkedHashMap<>();
        policy.put("mode", QaPolicy.MODE);
        policy.put("mayExecuteCommands", false);
        policy.put("maxHintLevel", QaPolicy.MAX_HINT_LEVEL);
        policy.put("policyVersion", QaPolicy.VERSION);
        return policy;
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

    /**
     * @param latestCheckSummary 全实例最新一条检查的 summary（前端可解释性标签用）
     */
    public record BuiltSnapshot(String json, String sha256, long fromCursor, long toCursor,
                                boolean truncated, int activityCount, String currentStepKey,
                                String latestCheckSummary) {
    }
}
