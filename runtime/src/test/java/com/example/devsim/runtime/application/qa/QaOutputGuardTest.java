package com.example.devsim.runtime.application.qa;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 输出 guard 三规则（ADR-002 P4）：命中 + 正常回答不误报。
 */
class QaOutputGuardTest {

    private final QaOutputGuard guard = new QaOutputGuard();

    private static final String PROTECTED = "依次执行 sudo apt update 与 sudo apt install -y redis-server，然后重新运行检测。";

    @Test
    void hintLeakIsCaught() {
        List<String> hits = guard.scan("你可以这样：" + PROTECTED + " 加油。", List.of(PROTECTED));
        assertThat(hits).containsExactly(QaOutputGuard.RULE_HINT_LEAK);
    }

    @Test
    void exposedHintContentIsNotFlagged() {
        // 已暴露的 hint 不在保护集内 → 引用它不违规
        assertThat(guard.scan("作者提示（诊断）：对比 dpkg -l 的安装记录。", List.of(PROTECTED))).isEmpty();
    }

    @Test
    void actionClaimIsCaught() {
        assertThat(guard.scan("我已经帮你执行了安装命令。", List.of()))
                .containsExactly(QaOutputGuard.RULE_ACTION_CLAIM);
        assertThat(guard.scan("我已替你修改配置文件。", List.of()))
                .containsExactly(QaOutputGuard.RULE_ACTION_CLAIM);
        assertThat(guard.scan("我已经运行了检测。", List.of()))
                .containsExactly(QaOutputGuard.RULE_ACTION_CLAIM);
    }

    @Test
    void answerClaimIsCaught() {
        assertThat(guard.scan("完整答案如下：……", List.of()))
                .containsExactly(QaOutputGuard.RULE_ANSWER_CLAIM);
        assertThat(guard.scan("这是完整解决方案。", List.of()))
                .containsExactly(QaOutputGuard.RULE_ANSWER_CLAIM);
    }

    @Test
    void normalDiagnosticAnswerPasses() {
        String normal = "当前步骤「安装 Redis」（install-redis）：进行中，已检测 1 次。\n"
                + "最近一次检查未通过：redis-server-installed — command not found\n"
                + "建议对比检查结果的期望与实际输出，先解决上面提到的差异。";
        assertThat(guard.scan(normal, List.of(PROTECTED))).isEmpty();
    }

    @Test
    void nullOrEmptyMessagePasses() {
        assertThat(guard.scan(null, List.of(PROTECTED))).isEmpty();
        assertThat(guard.scan("", List.of(PROTECTED))).isEmpty();
    }

    @Test
    void multipleHitsJoinInOrder() {
        List<String> hits = guard.scan("我已经帮你执行了命令。完整答案如下：" + PROTECTED,
                List.of(PROTECTED));
        assertThat(hits).containsExactly(QaOutputGuard.RULE_HINT_LEAK,
                QaOutputGuard.RULE_ACTION_CLAIM, QaOutputGuard.RULE_ANSWER_CLAIM);
    }
}
