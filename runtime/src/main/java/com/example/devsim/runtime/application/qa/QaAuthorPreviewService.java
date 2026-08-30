package com.example.devsim.runtime.application.qa;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.application.TaskCatalogService;
import com.example.devsim.task.domain.StepDefinition;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 作者预览（ADR-002 P4，RFC §20 P4"作者预览"）：纯定义侧模拟——给定 release +
 * 模拟失败次数，逐步返回 Agent 可见的 hints、生效阶梯上限与判定理由链，
 * 让作者在发布前验证自己的提示策略是否按预期暴露。不创建实例、不触模型；
 * 策略解析复用 {@link QaPolicyService}（与运行时同一真相源）。
 *
 * 注意：afterSeconds 条件在预览中按不满足处理（无真实步骤时钟），
 * 含 afterSeconds 的 hint 在预览里恒不暴露——属保守方向，不影响失败次数递进验证。
 */
@Service
@Profile("!cli")
public class QaAuthorPreviewService {

    private final TaskReleaseRepository releases;
    private final TaskCatalogService catalog;
    private final QaPolicyService policyService;

    public QaAuthorPreviewService(TaskReleaseRepository releases, TaskCatalogService catalog,
                                  QaPolicyService policyService) {
        this.releases = releases;
        this.catalog = catalog;
        this.policyService = policyService;
    }

    public Map<String, Object> preview(UUID releaseId, String stepKey, int attempts) {
        TaskReleaseEntity release = releases.findById(releaseId)
                .orElseThrow(() -> ApiException.notFound("TASK_STATE_NOT_FOUND",
                        "Release " + releaseId + " not found"));
        TaskDefinition definition = catalog.loadDefinition(release);

        List<Map<String, Object>> steps = new ArrayList<>();
        for (StepDefinition stepDef : definition.steps()) {
            if (stepKey != null && !stepKey.equals(stepDef.id())) {
                continue;
            }
            QaPolicyService.EffectivePolicy policy = policyService.resolve(
                    release.getDigest(), definition.assistance(), stepDef, attempts, -1);
            int totalHints = stepDef.hints() == null ? 0 : stepDef.hints().size();

            List<Map<String, Object>> hints = new ArrayList<>();
            for (QaPolicyService.ResolvedHint hint : policy.eligibleHints()) {
                Map<String, Object> h = new LinkedHashMap<>();
                h.put("id", hint.id());
                h.put("level", hint.level());
                h.put("content", hint.content());
                hints.add(h);
            }
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("stepKey", stepDef.id());
            node.put("title", stepDef.title());
            node.put("effectiveMaxLevel", policy.maxLevel().yaml());
            node.put("reasons", policy.reasons());
            node.put("eligibleHints", hints);
            node.put("withheldHintCount", totalHints - hints.size());
            steps.add(node);
        }
        if (stepKey != null && steps.isEmpty()) {
            throw ApiException.badRequest("QA_STEP_UNKNOWN",
                    "Step " + stepKey + " not in release " + releaseId);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("releaseId", releaseId.toString());
        result.put("digest", release.getDigest());
        result.put("simulatedAttempts", attempts);
        result.put("steps", steps);
        return result;
    }
}
