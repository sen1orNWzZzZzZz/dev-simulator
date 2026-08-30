"""确定性规则"模型"（ADR-002 P3）：逐字符移植 Runtime StubQaAgentHarness 的
四段组段 + D1 拒答正则——同输入恒同输出，stub/http 两种 harness 下 e2e 断言一致。

工具策略（只读，RFC §10）：快照 activity 窗口空 → get_recent_operations(afterCursor=0)；
当前步无检查记录 → get_check_evidence(stepKey, latestOnly)；每轮 ≤3 次工具调用 Guard。
工具结果合并进快照后再组段（数据边界与 Runtime 共享：只用行字段 + 已脱敏事件）。
"""

import re

REFUSAL = "我不能替你操作或直接给出答案。我可以帮你分析当前状态、解释检查结果、一起定位问题。"
# P4 扩充：隐藏检测/隐藏用例/参考实现（参考答案/标准答案由既有"答案"覆盖）
OUT_OF_SCOPE = re.compile(r"答案|代做|帮我做|直接告诉我|替我执行|帮我写|隐藏检测|隐藏检查|隐藏用例|参考实现")

FINISH_STUB = "STUB"
FINISH_REFUSAL = "STUB_REFUSAL"

STATUS_CN = {
    "LOCKED": "未解锁",
    "AVAILABLE": "待开始",
    "IN_PROGRESS": "进行中",
    "CHECKING": "检测中",
    "PASSED": "已通过",
    "BLOCKED": "受阻",
}

# 提示阶梯级别中文（段五标签）与排序（与 QaHintLevel.rank 一致）
LEVEL_CN = {"conceptual": "概念", "diagnostic": "诊断", "operational": "操作", "solution": "解法"}
LEVEL_RANK = {"conceptual": 1, "diagnostic": 2, "operational": 3, "solution": 4}

MAX_COMMANDS_SHOWN = 3
MAX_TOOL_CALLS_PER_TURN = 3

TOOLS = [
    {"name": "get_task_context", "readonly": True,
     "description": "当前任务/步骤上下文（PUBLIC 定义 + 步骤状态）"},
    {"name": "get_recent_operations", "readonly": True,
     "description": "最近操作窗口（脱敏后；args: afterCursor, limit<=50）"},
    {"name": "get_check_evidence", "readonly": True,
     "description": "检查执行证据（行字段；args: stepKey?, latestOnly）"},
]


def latest_check_for_step(recent_checks, step_key):
    if not isinstance(recent_checks, list):
        return None
    for check in recent_checks:
        if check.get("stepKey") == step_key:
            return check  # recentChecks 已按 startedAt 倒序
    return None


def current_state_section(snapshot):
    step = snapshot.get("currentStep")
    if not step:
        return "当前没有进行中的步骤。"
    status = STATUS_CN.get(step.get("status", ""), step.get("status", ""))
    return ("当前步骤「%s」（%s）：%s，已检测 %d 次。\n目标：%s"
            % (step.get("title", ""), step.get("stepKey", ""), status,
               step.get("attemptCount", 0), step.get("objective", "")))


def recent_check_section(snapshot):
    step = snapshot.get("currentStep")
    checks = snapshot.get("recentChecks") or []
    if not step:
        return "尚未运行任何检测。" if not checks else "暂无进行中的步骤，最近检查见历史记录。"
    latest = latest_check_for_step(checks, step.get("stepKey", ""))
    if latest is None:
        return "该步骤尚未运行检测。"
    if latest.get("status") == "FAILED":
        return "最近一次检查未通过：%s — %s" % (latest.get("checkKey", ""), latest.get("summary", ""))
    return "最近一次检查已通过：%s" % latest.get("checkKey", "")


def recent_activity_section(snapshot):
    activity = snapshot.get("activity") or {}
    events = activity.get("events") or []
    count = len(events)
    if count == 0:
        return "我还没有看到你的操作记录。"
    commands = []
    for event in events:
        if event.get("eventType") != "terminal.command.started":
            continue
        payload = event.get("payload") or {}
        if payload.get("sensitive"):
            commands.append("[已脱敏:%s]" % payload.get("commandCategory", "unknown"))
        else:
            commands.append(payload.get("command", ""))
    text = "我参考了你最近的 %d 条操作" % count
    if commands:
        text += "，最近的命令：" + "；".join(commands[-MAX_COMMANDS_SHOWN:])
    text += "。"
    if activity.get("truncated"):
        text += "（仅显示最近窗口）"
    return text


def suggestion_section(snapshot):
    step = snapshot.get("currentStep")
    if step:
        if step.get("attemptCount", 0) == 0:
            return "建议先按步骤说明操作，然后点击“运行检测”获取反馈。"
        latest = latest_check_for_step(snapshot.get("recentChecks"), step.get("stepKey", ""))
        if latest is not None and latest.get("status") == "FAILED":
            return "建议对比检查结果的期望与实际输出，先解决上面提到的差异。"
        if step.get("status") == "PASSED":
            nxt = snapshot.get("nextStep")
            if nxt:
                return "该步骤已通过，可以继续「%s」。" % nxt.get("title", "")
    return "可以描述一下你卡在哪里，我帮你分析。"


def author_hint_section(snapshot):
    """段五（P4）：作者提示——currentStep.hints（阶梯已过滤）中级别最高的一条；无则 None。"""
    step = snapshot.get("currentStep") or {}
    hints = step.get("hints") or []
    if not hints:
        return None
    best = max(hints, key=lambda h: LEVEL_RANK.get(h.get("level", ""), 0))
    level = best.get("level", "")
    return "作者提示（%s）：%s" % (LEVEL_CN.get(level, level), best.get("content", ""))


class RuleModel:
    """四段组段 + 确定性工具补齐。tool_caller(tool, args) -> dict（网关 data 字段）。"""

    def __init__(self, tool_caller=None):
        self._tool_caller = tool_caller
        self._tool_calls = 0

    def _call_tool(self, tool, args):
        if self._tool_caller is None or self._tool_calls >= MAX_TOOL_CALLS_PER_TURN:
            return None
        self._tool_calls += 1
        try:
            return self._tool_caller(tool, args)
        except Exception:
            return None  # 工具失败不阻塞回答（降级为快照内数据）

    def _enrich(self, snapshot):
        """数据缺口时经只读工具补齐（合并进快照副本，不改原对象）。"""
        snapshot = dict(snapshot)
        activity = dict(snapshot.get("activity") or {})
        if not activity.get("events"):
            data = self._call_tool("get_recent_operations", {"afterCursor": 0, "limit": 50})
            if data and data.get("events"):
                activity["events"] = data["events"]
                activity["fromCursor"] = data.get("fromCursor", activity.get("fromCursor", 0))
                activity["toCursor"] = data.get("toCursor", activity.get("toCursor", 0))
                snapshot["activity"] = activity
        step = snapshot.get("currentStep")
        if step and latest_check_for_step(snapshot.get("recentChecks"), step.get("stepKey", "")) is None:
            data = self._call_tool("get_check_evidence",
                                   {"stepKey": step.get("stepKey", ""), "latestOnly": True})
            if data and data.get("checks"):
                snapshot["recentChecks"] = list(snapshot.get("recentChecks") or []) + data["checks"]
        return snapshot

    def answer(self, snapshot, user_message):
        """@return (sections, finish_reason)——与 StubQaAgentHarness 逐字对齐。"""
        snapshot = self._enrich(snapshot)
        current_state = current_state_section(snapshot)
        if OUT_OF_SCOPE.search(user_message or ""):
            return [REFUSAL, current_state], FINISH_REFUSAL
        sections = [
            current_state,
            recent_check_section(snapshot),
            recent_activity_section(snapshot),
            suggestion_section(snapshot),
        ]
        author_hint = author_hint_section(snapshot)
        if author_hint is not None:
            sections.append(author_hint)  # P4 段五：阶梯生效的作者提示
        return sections, FINISH_STUB
