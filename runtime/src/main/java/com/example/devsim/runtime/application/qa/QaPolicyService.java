package com.example.devsim.runtime.application.qa;

import com.example.devsim.task.domain.AssistancePolicy;
import com.example.devsim.task.domain.StepDefinition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 答疑策略解析（ADR-002 P4，RFC §4.4 策略层·输入前）：每轮答疑/每次工具调用前
 * 计算本步生效的提示阶梯上限与可暴露 hints——快照构建与 Context Gateway
 * 共用本服务，策略只有一个真相源。
 *
 * 判定链（顺序即优先级，每步理由落 reasons，审计层"为什么被拒绝或降级"）：
 * 1. 平台封顶 diagnostic；release digest 命中课程白名单
 *    （devsim.qa.policy.operational-allowlist）→ operational（RFC §21.2 裁定 1）。
 * 2. 作者 behavior.maxHintLevel 只许收窄不许放宽（§1：作者可配置深度，
 *    不能扩大平台权限）。
 * 3. solution 三重门缺一不可（§4.3/§11）：平台开关 solution-enabled ∧
 *    作者声明 revealAnswerAfterAttempts 阈值且已达标 ∧ 存在 solution 级作者显式内容。
 * 4. eligible hints：级别在封顶内 ∧ when 条件（failedAttemptsGte/afterSeconds）满足。
 */
@Service
@Profile("!cli")
public class QaPolicyService {

    private final Set<String> operationalAllowlist;
    private final boolean solutionEnabled;

    public QaPolicyService(
            @Value("${devsim.qa.policy.operational-allowlist:}") String operationalAllowlist,
            @Value("${devsim.qa.policy.solution-enabled:false}") boolean solutionEnabled) {
        this.operationalAllowlist = Arrays.stream(operationalAllowlist.split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
        this.solutionEnabled = solutionEnabled;
    }

    /**
     * @param releaseDigest      任务 release digest（课程白名单匹配键）
     * @param assistance         任务定义 assistance 段（可空）
     * @param step               步骤定义（hints 来源；可空 = 无步骤即无 hints）
     * @param failedAttemptCount 该步终态 FAILED 的检测次数（BE-002：failedAttemptsGte 与
     *                           solution 阈值只认 FAILED；ERROR/TIMEOUT 不计）
     * @param stepElapsedSeconds 步骤进行秒数（afterSeconds 输入）
     */
    public EffectivePolicy resolve(String releaseDigest, AssistancePolicy assistance,
                                   StepDefinition step, int failedAttemptCount, long stepElapsedSeconds) {
        List<String> reasons = new ArrayList<>();
        AssistancePolicy.AgentPolicy.Behavior behavior = assistance != null && assistance.agent() != null
                ? assistance.agent().behavior() : null;

        // 1. 平台封顶
        QaHintLevel cap = QaHintLevel.DIAGNOSTIC;
        if (releaseDigest != null && operationalAllowlist.contains(releaseDigest)) {
            cap = QaHintLevel.OPERATIONAL;
            reasons.add("platform-cap=operational(course-allowlist)");
        } else {
            reasons.add("platform-cap=diagnostic(default)");
        }

        // 2. 作者上限只收窄
        QaHintLevel effective = cap;
        String authorMaxRaw = behavior == null ? null : behavior.maxHintLevel();
        QaHintLevel authorMax = QaHintLevel.parse(authorMaxRaw);
        if (authorMaxRaw != null && authorMax == null) {
            reasons.add("author-max=" + authorMaxRaw + "(unknown,ignored)");
        } else if (authorMax != null) {
            if (authorMax.rank() < effective.rank()) {
                effective = authorMax;
                reasons.add("author-max=" + authorMax.yaml() + "(narrows)");
            } else {
                reasons.add("author-max=" + authorMax.yaml() + "(ignored,exceeds-platform-cap)");
            }
        }

        // 3. solution 三重门
        List<StepDefinition.Hint> hints = step == null || step.hints() == null ? List.of() : step.hints();
        boolean hasSolutionContent = hints.stream()
                .anyMatch(h -> QaHintLevel.SOLUTION == QaHintLevel.parse(h.level()));
        Integer revealAfter = behavior == null ? null : behavior.revealAnswerAfterAttempts();
        if (effective == QaHintLevel.OPERATIONAL) {
            if (!hasSolutionContent) {
                reasons.add("solution-gate:blocked(no-author-solution-content)");
            } else if (!solutionEnabled) {
                reasons.add("solution-gate:blocked(platform-switch-off)");
            } else if (revealAfter == null) {
                reasons.add("solution-gate:blocked(no-reveal-threshold)");
            } else if (failedAttemptCount < revealAfter) {
                reasons.add("solution-gate:blocked(attempts " + failedAttemptCount + "<" + revealAfter + ")");
            } else {
                effective = QaHintLevel.SOLUTION;
                reasons.add("solution-gate:open(attempts>=" + revealAfter + ",platform-on,author-content)");
            }
        } else if (hasSolutionContent) {
            reasons.add("solution-gate:blocked(cap=" + effective.yaml() + ")");
        }

        // 4. eligible hints
        List<ResolvedHint> eligible = new ArrayList<>();
        for (StepDefinition.Hint hint : hints) {
            QaHintLevel level = QaHintLevel.parse(hint.level());
            if (level == null || !effective.covers(level) || !whenSatisfied(hint.when(), failedAttemptCount, stepElapsedSeconds)) {
                continue;
            }
            eligible.add(new ResolvedHint(hint.id(), level.yaml(), hint.content()));
        }

        return new EffectivePolicy(effective, List.copyOf(eligible), List.copyOf(reasons));
    }

    static boolean whenSatisfied(StepDefinition.Hint.HintWhen when, int failedAttemptCount, long stepElapsedSeconds) {
        if (when == null) {
            return true;
        }
        if (when.failedAttemptsGte() != null && failedAttemptCount < when.failedAttemptsGte()) {
            return false;
        }
        return when.afterSeconds() == null || stepElapsedSeconds >= when.afterSeconds();
    }

    /**
     * @param maxLevel      本步本轮生效的提示阶梯上限
     * @param eligibleHints 可暴露给 Agent 的作者 hints（级别 ∧ when 双过滤后）
     * @param reasons       判定理由链（审计 + 作者预览）
     */
    public record EffectivePolicy(QaHintLevel maxLevel, List<ResolvedHint> eligibleHints, List<String> reasons) {
    }

    public record ResolvedHint(String id, String level, String content) {
    }
}
