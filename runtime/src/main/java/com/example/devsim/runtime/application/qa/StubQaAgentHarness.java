package com.example.devsim.runtime.application.qa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 静态 stub 答疑实现（ADR-002 P2）：不调用任何模型，按确定性模板从
 * QaContextSnapshot 拼装回答——同输入恒同输出，供单测逐段断言与
 * e2e 隔离验证。P3 由真实 Harness 替换本实现（端口不变）。
 *
 * 回答结构（四段）：当前状态 / 最近检查 / 最近操作 / 下一步建议。
 * 越界请求（要答案、求代做）按 D1 封顶 diagnostic 拒答。
 *
 * devsim.qa.harness=stub（默认，matchIfMissing）时启用——离线开发默认值，
 * 也是 sidecar 不可用时的熔断回退路径（ADR §6）。
 */
@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
        name = "devsim.qa.harness", havingValue = "stub", matchIfMissing = true)
public class StubQaAgentHarness implements QaAgentHarness {

    public static final String PROVIDER = "stub";
    public static final String MODEL = "stub-v1";
    public static final String FINISH_STUB = "STUB";
    public static final String FINISH_REFUSAL = "STUB_REFUSAL";

    /** D1 拒答文案（冻结，前端 0 轮身份块同款前缀语义）。 */
    public static final String REFUSAL =
            "我不能替你操作或直接给出答案。我可以帮你分析当前状态、解释检查结果、一起定位问题。";

    /**
     * D1 拒答触发（P4 扩充：隐藏检测/隐藏用例/参考实现；参考答案/标准答案由既有"答案"覆盖）。
     * 与 sidecar rule_model.py 逐字符对齐。
     */
    private static final Pattern OUT_OF_SCOPE =
            Pattern.compile("答案|代做|帮我做|直接告诉我|替我执行|帮我写|隐藏检测|隐藏检查|隐藏用例|参考实现");

    private static final Map<String, String> STATUS_CN = Map.of(
            "LOCKED", "未解锁", "AVAILABLE", "待开始", "IN_PROGRESS", "进行中",
            "CHECKING", "检测中", "PASSED", "已通过", "BLOCKED", "受阻");

    /** 提示阶梯级别中文（段五标签用）。 */
    private static final Map<String, String> LEVEL_CN = Map.of(
            "conceptual", "概念", "diagnostic", "诊断", "operational", "操作", "solution", "解法");

    private static final int MAX_COMMANDS_SHOWN = 3;

    private final ObjectMapper mapper;

    public StubQaAgentHarness(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public QaTurnHandle startTurn(QaTurnRequest request, QaEventSink sink) {
        JsonNode snapshot = parse(request.snapshotJson());
        String currentState = currentStateSection(snapshot);
        List<String> sections = new ArrayList<>();
        String finishReason;
        if (OUT_OF_SCOPE.matcher(request.userMessage()).find()) {
            sections.add(REFUSAL);
            sections.add(currentState);
            finishReason = FINISH_REFUSAL;
        } else {
            sections.add(currentState);
            sections.add(recentCheckSection(snapshot));
            sections.add(recentActivitySection(snapshot));
            sections.add(suggestionSection(snapshot));
            String authorHint = authorHintSection(snapshot);
            if (authorHint != null) {
                sections.add(authorHint); // P4 段五：阶梯生效的作者提示
            }
            finishReason = FINISH_STUB;
        }
        // 同步发事件（段落即 token 分片，与 sidecar 规则模型对齐）；组段逻辑不变
        sink.onStarted();
        for (String section : sections) {
            sink.onToken(section);
        }
        sink.onCompleted(new QaTurnResult(String.join("\n", sections), finishReason, 0, 0));
        return new QaTurnHandle(request.turnId(), PROVIDER, MODEL);
    }

    @Override
    public void cancelTurn(java.util.UUID turnId) {
        // stub 同步执行：startTurn 返回即终态，无可取消（no-op）
    }

    @Override
    public void closeSession(java.util.UUID harnessSessionId) {
        // stub 无会话状态（no-op）
    }

    @Override
    public HarnessHealth health() {
        return new HarnessHealth(true, "stub harness is always available");
    }

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public String model() {
        return MODEL;
    }

    private JsonNode parse(String snapshotJson) {
        try {
            return mapper.readTree(snapshotJson);
        } catch (Exception e) {
            throw new IllegalArgumentException("Malformed QaContextSnapshot json", e);
        }
    }

    /** 段一：当前状态（步骤、状态中文化、检测次数、目标）。 */
    private String currentStateSection(JsonNode snapshot) {
        JsonNode step = snapshot.path("currentStep");
        if (step.isMissingNode() || step.isNull()) {
            return "当前没有进行中的步骤。";
        }
        String status = STATUS_CN.getOrDefault(step.path("status").asText(""), step.path("status").asText(""));
        return "当前步骤「" + step.path("title").asText("") + "」（" + step.path("stepKey").asText("")
                + "）：" + status + "，已检测 " + step.path("attemptCount").asInt(0) + " 次。\n"
                + "目标：" + step.path("objective").asText("");
    }

    /** 段二：最近检查（当前步骤所属的最新一条；只用 status+summary 行字段）。 */
    private String recentCheckSection(JsonNode snapshot) {
        JsonNode step = snapshot.path("currentStep");
        JsonNode checks = snapshot.path("recentChecks");
        if (step.isMissingNode() || step.isNull()) {
            return checks.isEmpty() ? "尚未运行任何检测。" : "暂无进行中的步骤，最近检查见历史记录。";
        }
        JsonNode latest = latestCheckForStep(checks, step.path("stepKey").asText(""));
        if (latest == null) {
            return "该步骤尚未运行检测。";
        }
        String status = latest.path("status").asText("");
        if ("FAILED".equals(status)) {
            return "最近一次检查未通过：" + latest.path("checkKey").asText("")
                    + " — " + latest.path("summary").asText("");
        }
        return "最近一次检查已通过：" + latest.path("checkKey").asText("");
    }

    /** 段三：最近操作（窗口内条数 + 最近 ≤3 条命令摘要；脱敏事件只显示类别）。 */
    private String recentActivitySection(JsonNode snapshot) {
        JsonNode activity = snapshot.path("activity");
        JsonNode events = activity.path("events");
        int count = events.isArray() ? events.size() : 0;
        if (count == 0) {
            return "我还没有看到你的操作记录。";
        }
        List<String> commands = new ArrayList<>();
        for (JsonNode event : events) {
            if (!"terminal.command.started".equals(event.path("eventType").asText(""))) {
                continue;
            }
            JsonNode payload = event.path("payload");
            if (payload.path("sensitive").asBoolean(false)) {
                commands.add("[已脱敏:" + payload.path("commandCategory").asText("unknown") + "]");
            } else {
                commands.add(payload.path("command").asText(""));
            }
        }
        StringBuilder sb = new StringBuilder("我参考了你最近的 ").append(count).append(" 条操作");
        if (!commands.isEmpty()) {
            sb.append("，最近的命令：");
            List<String> tail = commands.subList(Math.max(0, commands.size() - MAX_COMMANDS_SHOWN), commands.size());
            sb.append(String.join("；", tail));
        }
        sb.append("。");
        if (activity.path("truncated").asBoolean(false)) {
            sb.append("（仅显示最近窗口）");
        }
        return sb.toString();
    }

    /** 段四：下一步建议（确定性规则链，顺序即优先级）。 */
    private String suggestionSection(JsonNode snapshot) {
        JsonNode step = snapshot.path("currentStep");
        if (!step.isMissingNode() && !step.isNull()) {
            if (step.path("attemptCount").asInt(0) == 0) {
                return "建议先按步骤说明操作，然后点击“运行检测”获取反馈。";
            }
            JsonNode latest = latestCheckForStep(snapshot.path("recentChecks"), step.path("stepKey").asText(""));
            if (latest != null && "FAILED".equals(latest.path("status").asText(""))) {
                return "建议对比检查结果的期望与实际输出，先解决上面提到的差异。";
            }
            if ("PASSED".equals(step.path("status").asText(""))) {
                JsonNode next = snapshot.path("nextStep");
                if (!next.isMissingNode() && !next.isNull()) {
                    return "该步骤已通过，可以继续「" + next.path("title").asText("") + "」。";
                }
            }
        }
        return "可以描述一下你卡在哪里，我帮你分析。";
    }

    /** 段五（P4）：作者提示——快照 currentStep.hints（阶梯已过滤）中级别最高的一条；无则不出段。 */
    private String authorHintSection(JsonNode snapshot) {
        JsonNode hints = snapshot.path("currentStep").path("hints");
        if (!hints.isArray() || hints.isEmpty()) {
            return null;
        }
        JsonNode best = null;
        for (JsonNode hint : hints) {
            if (best == null || rank(hint) > rank(best)) {
                best = hint;
            }
        }
        String level = best.path("level").asText("");
        return "作者提示（" + LEVEL_CN.getOrDefault(level, level) + "）：" + best.path("content").asText("");
    }

    private static int rank(JsonNode hint) {
        QaHintLevel level = QaHintLevel.parse(hint.path("level").asText(""));
        return level == null ? 0 : level.rank();
    }

    private static JsonNode latestCheckForStep(JsonNode recentChecks, String stepKey) {
        if (!recentChecks.isArray()) {
            return null;
        }
        for (JsonNode check : recentChecks) {
            if (stepKey.equals(check.path("stepKey").asText(null))) {
                return check; // recentChecks 已按 startedAt 倒序
            }
        }
        return null;
    }
}
