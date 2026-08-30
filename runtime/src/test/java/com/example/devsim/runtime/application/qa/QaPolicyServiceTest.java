package com.example.devsim.runtime.application.qa;

import com.example.devsim.task.domain.AssistancePolicy;
import com.example.devsim.task.domain.StepDefinition;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QaPolicyService 阶梯矩阵（ADR-002 P4）：平台封顶/课程白名单/作者收窄/
 * solution 三重门缺一各态/when 两条件/reasons 链。
 */
class QaPolicyServiceTest {

    private static final String DIGEST = "digest-x";

    private final QaPolicyService defaultService = new QaPolicyService("", false);

    private static StepDefinition stepWithHints(StepDefinition.Hint... hints) {
        return new StepDefinition("s1", "步骤一", "目标", "说明", null, null, null,
                null, null, List.of(hints), null);
    }

    private static StepDefinition.Hint hint(String id, String level, Integer failedAttemptsGte) {
        return new StepDefinition.Hint(id,
                failedAttemptsGte == null ? null : new StepDefinition.Hint.HintWhen(failedAttemptsGte, null),
                level, "内容-" + id);
    }

    private static AssistancePolicy assistance(String maxHintLevel, Integer revealAfter) {
        return new AssistancePolicy(new AssistancePolicy.AgentPolicy(true, "guided", null, null,
                new AssistancePolicy.AgentPolicy.Behavior("progressive-hints", false, maxHintLevel, revealAfter)));
    }

    @Test
    void defaultCapIsDiagnosticAndExposesTwoLevels() {
        StepDefinition step = stepWithHints(
                hint("h-c", "conceptual", null), hint("h-d", "diagnostic", null),
                hint("h-o", "operational", null), hint("h-s", "solution", null));

        QaPolicyService.EffectivePolicy policy = defaultService.resolve(DIGEST, null, step, 10, 100);

        assertThat(policy.maxLevel()).isEqualTo(QaHintLevel.DIAGNOSTIC);
        assertThat(policy.eligibleHints()).extracting(QaPolicyService.ResolvedHint::id)
                .containsExactly("h-c", "h-d");
        assertThat(policy.reasons()).contains("platform-cap=diagnostic(default)",
                "solution-gate:blocked(cap=diagnostic)");
    }

    @Test
    void courseAllowlistRaisesCapToOperational() {
        QaPolicyService service = new QaPolicyService(DIGEST + ", other", false);
        StepDefinition step = stepWithHints(hint("h-o", "operational", null));

        QaPolicyService.EffectivePolicy policy = service.resolve(DIGEST, null, step, 0, 0);

        assertThat(policy.maxLevel()).isEqualTo(QaHintLevel.OPERATIONAL);
        assertThat(policy.eligibleHints()).hasSize(1);
        assertThat(policy.reasons()).contains("platform-cap=operational(course-allowlist)");
    }

    @Test
    void authorMaxOnlyNarrowsNeverWidens() {
        StepDefinition step = stepWithHints(hint("h-d", "diagnostic", null));
        AssistancePolicy narrows = assistance("conceptual", null);
        AssistancePolicy widens = assistance("solution", null);

        QaPolicyService.EffectivePolicy narrowed = defaultService.resolve(DIGEST, narrows, step, 0, 0);
        assertThat(narrowed.maxLevel()).isEqualTo(QaHintLevel.CONCEPTUAL);
        assertThat(narrowed.eligibleHints()).isEmpty();
        assertThat(narrowed.reasons()).contains("author-max=conceptual(narrows)");

        QaPolicyService.EffectivePolicy notWidened = defaultService.resolve(DIGEST, widens, step, 0, 0);
        assertThat(notWidened.maxLevel()).isEqualTo(QaHintLevel.DIAGNOSTIC);
        assertThat(notWidened.reasons()).contains("author-max=solution(ignored,exceeds-platform-cap)");
    }

    @Test
    void solutionTripleGateRequiresAllThree() {
        QaPolicyService service = new QaPolicyService(DIGEST, true);
        StepDefinition step = stepWithHints(hint("h-s", "solution", null));
        AssistancePolicy withThreshold = assistance(null, 3);

        // 全开：白名单 + 开关 + 阈值达标 + 作者内容 → solution
        QaPolicyService.EffectivePolicy open = service.resolve(DIGEST, withThreshold, step, 3, 0);
        assertThat(open.maxLevel()).isEqualTo(QaHintLevel.SOLUTION);
        assertThat(open.eligibleHints()).extracting(QaPolicyService.ResolvedHint::id).containsExactly("h-s");
        assertThat(open.reasons()).anySatisfy(r -> assertThat(r).startsWith("solution-gate:open"));

        // 缺平台开关
        QaPolicyService offService = new QaPolicyService(DIGEST, false);
        assertThat(offService.resolve(DIGEST, withThreshold, step, 9, 0).maxLevel())
                .isEqualTo(QaHintLevel.OPERATIONAL);
        assertThat(offService.resolve(DIGEST, withThreshold, step, 9, 0).reasons())
                .contains("solution-gate:blocked(platform-switch-off)");

        // 缺阈值达标
        QaPolicyService.EffectivePolicy underAge = service.resolve(DIGEST, withThreshold, step, 2, 0);
        assertThat(underAge.maxLevel()).isEqualTo(QaHintLevel.OPERATIONAL);
        assertThat(underAge.reasons()).contains("solution-gate:blocked(attempts 2<3)");

        // 缺作者阈值声明
        assertThat(service.resolve(DIGEST, assistance(null, null), step, 99, 0).reasons())
                .contains("solution-gate:blocked(no-reveal-threshold)");

        // 缺作者 solution 内容
        StepDefinition noSolution = stepWithHints(hint("h-o", "operational", null));
        assertThat(service.resolve(DIGEST, withThreshold, noSolution, 99, 0).reasons())
                .contains("solution-gate:blocked(no-author-solution-content)");
    }

    @Test
    void whenConditionsGateExposure() {
        StepDefinition step = stepWithHints(
                hint("h-always", "conceptual", null),
                hint("h-after2", "diagnostic", 2));

        assertThat(defaultService.resolve(DIGEST, null, step, 1, 0).eligibleHints())
                .extracting(QaPolicyService.ResolvedHint::id).containsExactly("h-always");
        assertThat(defaultService.resolve(DIGEST, null, step, 2, 0).eligibleHints())
                .extracting(QaPolicyService.ResolvedHint::id).containsExactly("h-always", "h-after2");
    }

    @Test
    void afterSecondsConditionUsesElapsedTime() {
        StepDefinition.Hint timed = new StepDefinition.Hint("h-t",
                new StepDefinition.Hint.HintWhen(null, 60), "conceptual", "内容-h-t");
        StepDefinition step = stepWithHints(timed);

        assertThat(defaultService.resolve(DIGEST, null, step, 0, 59).eligibleHints()).isEmpty();
        assertThat(defaultService.resolve(DIGEST, null, step, 0, 60).eligibleHints()).hasSize(1);
    }

    @Test
    void unknownLevelHintIsSkippedNotFatal() {
        StepDefinition step = stepWithHints(hint("h-x", "gibberish", null), hint("h-c", "conceptual", null));

        QaPolicyService.EffectivePolicy policy = defaultService.resolve(DIGEST, null, step, 0, 0);

        assertThat(policy.eligibleHints()).extracting(QaPolicyService.ResolvedHint::id).containsExactly("h-c");
    }

    @Test
    void nullStepYieldsEmptyHintsButStillResolves() {
        QaPolicyService.EffectivePolicy policy = defaultService.resolve(DIGEST, null, null, 0, 0);

        assertThat(policy.maxLevel()).isEqualTo(QaHintLevel.DIAGNOSTIC);
        assertThat(policy.eligibleHints()).isEmpty();
    }
}
