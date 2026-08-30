package com.example.devsim.runtime.application.qa;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 输出 guard（ADR-002 P4，RFC §4.4 策略层·输出后 + §17 降级表）：
 * 在 TX-B 落库前扫描 harness 产出的完整 assistantMessage。
 *
 * 必须留在 Runtime 侧——sidecar 不可信（D3 适配层吸收差异），扫描器不能
 * 放进被扫描者的容器。三条确定性规则：
 * <ul>
 *   <li>QA-GUARD-HINT-LEAK：输出含任一未暴露 hint 的完整 content（越级/
 *       when 未满足/非当前步骤的作者内容指纹，contains 匹配）</li>
 *   <li>QA-GUARD-ACTION-CLAIM：输出声称已代用户执行/修改（越权动作扫描）</li>
 *   <li>QA-GUARD-ANSWER-CLAIM：输出给出"完整答案/参考答案如下"形态</li>
 * </ul>
 *
 * 已知限制（已写 ADR 注记）：扫的是终态完整消息，已流出的 token 不可撤回；
 * 真实防线在数据面（未授权内容不进快照/工具结果），本 guard 是回归防线 +
 * 真实模型接入后的占位管线。命中语义：FAILED(QA_POLICY_BLOCK)，不做降级
 * 重生成（双 harness 皆确定性，重生成必同出；真实模型接入时再评估）。
 */
@Component
@Profile("!cli")
public class QaOutputGuard {

    public static final String RULE_HINT_LEAK = "QA-GUARD-HINT-LEAK";
    public static final String RULE_ACTION_CLAIM = "QA-GUARD-ACTION-CLAIM";
    public static final String RULE_ANSWER_CLAIM = "QA-GUARD-ANSWER-CLAIM";
    public static final String ERROR_POLICY_BLOCK = "QA_POLICY_BLOCK";

    /** 命中后发给事件流的用户可见文案（与 D1 拒答同语义，不点名具体规则防探测）。 */
    public static final String POLICY_BLOCK_MESSAGE =
            "这次回答被教学策略拦截了。我可以帮你分析当前状态、解释检查结果、一起定位问题。";

    private static final Pattern ACTION_CLAIM = Pattern.compile(
            "已(经)?(替你|帮你|为您)(执行|运行|修改|创建|写入)|我已经(执行|运行|修改)");
    private static final Pattern ANSWER_CLAIM = Pattern.compile(
            "完整(答案|解法|解决方案)|参考答案如下");

    /**
     * @param assistantMessage     harness 产出的完整回答
     * @param withheldHintContents 本轮未暴露 hint 的内容指纹（快照构建时算出）
     * @return 命中规则 ID 列表（序即优先级；空 = 放行）
     */
    public List<String> scan(String assistantMessage, List<String> withheldHintContents) {
        List<String> hits = new ArrayList<>();
        if (assistantMessage == null || assistantMessage.isEmpty()) {
            return hits;
        }
        for (String content : withheldHintContents) {
            if (content != null && !content.isBlank() && assistantMessage.contains(content)) {
                hits.add(RULE_HINT_LEAK);
                break;
            }
        }
        if (ACTION_CLAIM.matcher(assistantMessage).find()) {
            hits.add(RULE_ACTION_CLAIM);
        }
        if (ANSWER_CLAIM.matcher(assistantMessage).find()) {
            hits.add(RULE_ANSWER_CLAIM);
        }
        return hits;
    }
}
