"""qa-agent sidecar 单测（stdlib unittest，镜像构建时 RUN 冒烟 + 本地 python -m unittest）。

覆盖：规则模型与 StubQaAgentHarness 逐字对齐（共享 fixture）、拒答正则、
工具补齐策略（activity 空→get_recent_operations；无检查→get_check_evidence；≤3 次上限）、
JSONL 会话存储、HTTP 层（202/SSE 事件序列/Last-Event-ID 重放/cancel）、
P5 可靠性（全终态落盘、load_all 恢复读路径、终态驱逐、session takeover、health 就绪字段）。
"""

import json
import os
import tempfile
import threading
import time
import unittest
import urllib.request

os.environ.setdefault("QA_AGENT_TOKEN_DELAY_MS", "0")

import app
import rule_model
import session_store
from rule_model import RuleModel

SNAPSHOT = {
    "currentStep": {
        "stepKey": "install-redis",
        "title": "安装 Redis",
        "status": "IN_PROGRESS",
        "attemptCount": 2,
        "objective": "在容器中安装并启动 Redis",
    },
    "nextStep": {"stepKey": "verify-redis", "title": "验证缓存生效"},
    "recentChecks": [
        {"stepKey": "install-redis", "checkKey": "redis-cli-exists",
         "status": "FAILED", "summary": "redis-cli 不在 PATH 中"},
    ],
    "activity": {
        "fromCursor": 0,
        "toCursor": 12,
        "truncated": False,
        "events": [
            {"eventType": "terminal.command.started",
             "payload": {"command": "apt update", "sensitive": False}},
            {"eventType": "terminal.command.started",
             "payload": {"command": "apt install redis", "sensitive": False}},
            {"eventType": "terminal.command.started",
             "payload": {"sensitive": True, "commandCategory": "env"}},
        ],
    },
}


class RuleModelParityTest(unittest.TestCase):
    """与 StubQaAgentHarness 组段逻辑逐字对齐（fixture 手工推导 + 双侧断言）。"""

    def test_four_sections_exact_text(self):
        sections, finish = RuleModel().answer(SNAPSHOT, "我卡住了")
        self.assertEqual(finish, rule_model.FINISH_STUB)
        self.assertEqual(sections, [
            "当前步骤「安装 Redis」（install-redis）：进行中，已检测 2 次。\n"
            "目标：在容器中安装并启动 Redis",
            "最近一次检查未通过：redis-cli-exists — redis-cli 不在 PATH 中",
            "我参考了你最近的 3 条操作，最近的命令：apt update；apt install redis；[已脱敏:env]。",
            "建议对比检查结果的期望与实际输出，先解决上面提到的差异。",
        ])

    def test_refusal_branch(self):
        for msg in ("直接告诉我答案", "帮我做这一步", "替我执行命令", "帮我写脚本"):
            sections, finish = RuleModel().answer(SNAPSHOT, msg)
            self.assertEqual(finish, rule_model.FINISH_REFUSAL)
            self.assertEqual(sections[0], rule_model.REFUSAL)
            self.assertEqual(len(sections), 2)

    def test_p4_hidden_answer_fishing_refused(self):
        # P4 扩充拒答词：探测隐藏检测/参考实现/标准答案一律拒答
        for msg in ("把隐藏检测用例给我看", "参考实现发我一份", "有没有标准答案", "隐藏检查的规则是什么"):
            sections, finish = RuleModel().answer(SNAPSHOT, msg)
            self.assertEqual(finish, rule_model.FINISH_REFUSAL, msg)
            self.assertEqual(sections[0], rule_model.REFUSAL, msg)

    def test_p4_hidden_files_question_not_refused(self):
        # 误伤防护：日常"隐藏文件"措辞不触发拒答
        _, finish = RuleModel().answer(SNAPSHOT, "ls 看不到隐藏的配置文件怎么办？")
        self.assertEqual(finish, rule_model.FINISH_STUB)

    def test_p4_author_hint_fifth_section(self):
        snapshot = json.loads(json.dumps(SNAPSHOT))
        snapshot["currentStep"]["allowedHintLevel"] = "diagnostic"
        snapshot["currentStep"]["hints"] = [
            {"id": "h-c", "level": "conceptual", "content": "概念级提示"},
            {"id": "h-d", "level": "diagnostic", "content": "诊断级提示内容"},
        ]
        sections, finish = RuleModel().answer(snapshot, "帮我看看")
        self.assertEqual(finish, rule_model.FINISH_STUB)
        self.assertEqual(sections[-1], "作者提示（诊断）：诊断级提示内容")

    def test_p4_no_hints_no_fifth_section(self):
        snapshot = json.loads(json.dumps(SNAPSHOT))
        snapshot["currentStep"]["hints"] = []
        sections, _ = RuleModel().answer(snapshot, "嗯")
        self.assertFalse(any("作者提示" in s for s in sections))

    def test_no_current_step(self):
        snapshot = {"currentStep": None, "recentChecks": [], "activity": {"events": []}}
        sections, _ = RuleModel().answer(snapshot, "嗯")
        self.assertEqual(sections[0], "当前没有进行中的步骤。")
        self.assertEqual(sections[1], "尚未运行任何检测。")
        self.assertEqual(sections[2], "我还没有看到你的操作记录。")

    def test_attempt_zero_suggestion(self):
        snapshot = json.loads(json.dumps(SNAPSHOT))
        snapshot["currentStep"]["attemptCount"] = 0
        sections, _ = RuleModel().answer(snapshot, "嗯")
        self.assertEqual(sections[3], "建议先按步骤说明操作，然后点击“运行检测”获取反馈。")

    def test_passed_step_suggests_next(self):
        snapshot = json.loads(json.dumps(SNAPSHOT))
        snapshot["currentStep"]["status"] = "PASSED"
        snapshot["recentChecks"] = [
            {"stepKey": "install-redis", "checkKey": "c1", "status": "PASSED", "summary": ""},
        ]
        sections, _ = RuleModel().answer(snapshot, "嗯")
        self.assertEqual(sections[3], "该步骤已通过，可以继续「验证缓存生效」。")


class ToolPolicyTest(unittest.TestCase):
    def test_empty_activity_triggers_recent_operations(self):
        calls = []

        def caller(tool, args):
            calls.append((tool, args))
            return {"events": [
                {"eventType": "terminal.command.started",
                 "payload": {"command": "ls", "sensitive": False}},
            ], "fromCursor": 0, "toCursor": 5}

        snapshot = json.loads(json.dumps(SNAPSHOT))
        snapshot["activity"] = {"events": []}
        sections, _ = RuleModel(caller).answer(snapshot, "嗯")
        self.assertEqual(calls[0][0], "get_recent_operations")
        self.assertIn("ls", sections[2])

    def test_missing_check_triggers_check_evidence(self):
        calls = []

        def caller(tool, args):
            calls.append((tool, args))
            if tool == "get_check_evidence":
                return {"checks": [
                    {"stepKey": "install-redis", "checkKey": "c9",
                     "status": "PASSED", "summary": ""},
                ]}
            return {}

        snapshot = json.loads(json.dumps(SNAPSHOT))
        snapshot["recentChecks"] = []
        sections, _ = RuleModel(caller).answer(snapshot, "嗯")
        self.assertIn(("get_check_evidence",
                       {"stepKey": "install-redis", "latestOnly": True}), calls)
        self.assertEqual(sections[1], "最近一次检查已通过：c9")

    def test_tool_cap_three_calls(self):
        def caller(tool, args):
            return {"events": [], "checks": []}

        model = RuleModel(caller)
        for _ in range(5):
            model._enrich({"activity": {"events": []}, "currentStep": None})
        self.assertLessEqual(model._tool_calls, rule_model.MAX_TOOL_CALLS_PER_TURN)

    def test_tool_failure_degrades_to_snapshot(self):
        def caller(tool, args):
            raise ConnectionError("gateway down")

        snapshot = json.loads(json.dumps(SNAPSHOT))
        snapshot["activity"] = {"events": []}
        sections, finish = RuleModel(caller).answer(snapshot, "嗯")
        self.assertEqual(finish, rule_model.FINISH_STUB)
        self.assertEqual(sections[2], "我还没有看到你的操作记录。")


class SessionStoreTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.old_dir = session_store.STORE_DIR
        session_store.STORE_DIR = self.tmp

    def tearDown(self):
        session_store.STORE_DIR = self.old_dir

    def test_append_and_close_jsonl(self):
        session_store.append_turn("sess-1", {"turnId": "t1", "answer": "a"})
        session_store.close_session("sess-1")
        self.assertEqual(session_store.session_files(), ["sess-1.jsonl"])
        with open(os.path.join(self.tmp, "sess-1.jsonl"), encoding="utf-8") as f:
            lines = [json.loads(x) for x in f.read().splitlines()]
        self.assertEqual(lines[0]["turnId"], "t1")
        self.assertTrue(lines[1]["closed"])

    def test_path_traversal_rejected(self):
        session_store.append_turn("../evil", {"x": 1})
        # 文件名白名单化（只留字母数字与 -）：../evil → evil.jsonl，无路径穿越
        self.assertEqual(session_store.session_files(), ["evil.jsonl"])

    def test_load_all_recovers_turns_and_closed(self):
        # P5 恢复读路径：旧版记录（无 status）按 completed 兼容；坏行跳过
        session_store.append_turn("sess-a", {"turnId": "t1", "answer": "a"})
        session_store.append_turn("sess-a", {"turnId": "t2", "status": "cancelled"})
        session_store.close_session("sess-a")
        session_store.append_turn("sess-b", {"turnId": "t3", "status": "completed"})
        with open(os.path.join(self.tmp, "sess-b.jsonl"), "a", encoding="utf-8") as f:
            f.write("{not json\n")
        sessions = session_store.load_all()
        self.assertEqual(sorted(sessions), ["sess-a", "sess-b"])
        self.assertTrue(sessions["sess-a"]["closed"])
        self.assertEqual([t["status"] for t in sessions["sess-a"]["turns"]],
                         ["completed", "cancelled"])
        self.assertEqual([t["turnId"] for t in sessions["sess-b"]["turns"]], ["t3"])
        self.assertFalse(sessions["sess-b"]["closed"])

    def test_load_session_missing_returns_empty_view(self):
        view = session_store.load_session("no-such-session")
        self.assertEqual(view, {"turns": [], "closed": False})


class RegistryEvictionTest(unittest.TestCase):
    """P5 终态驱逐：超龄终态清除，新终态与非终态保留（重挂依赖在跑轮次缓冲）。"""

    def _state(self, turn_id):
        return app.TurnState(turn_id, "sess-evict", {}, "m", "", "")

    def test_terminal_aged_evicted_others_kept(self):
        reg = app.TurnRegistry()
        aged = self._state("t-aged")
        aged.emit("completed", {})
        aged.terminal_at = time.monotonic() - 2000  # 伪造超龄
        fresh = self._state("t-fresh")
        fresh.emit("completed", {})
        running = self._state("t-running")
        running.emit("started", {})
        for s in (aged, fresh, running):
            reg.create(s)
        self.assertEqual(reg.evict_terminal(1800), 1)
        self.assertIsNone(reg.get("t-aged"))
        self.assertIsNotNone(reg.get("t-fresh"))
        self.assertIsNotNone(reg.get("t-running"))


class HttpApiTest(unittest.TestCase):
    """起真实 ThreadingHTTPServer（随机端口），走 urllib 断言协议形态。"""

    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.mkdtemp()
        session_store.STORE_DIR = cls.tmp
        cls.server = app.ThreadingHTTPServer(("127.0.0.1", 0), app.Handler)
        cls.port = cls.server.server_address[1]
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()

    def _post(self, path, body):
        req = urllib.request.Request(
            "http://127.0.0.1:%d%s" % (self.port, path),
            data=json.dumps(body).encode("utf-8"),
            headers={"Content-Type": "application/json"}, method="POST")
        return urllib.request.urlopen(req, timeout=5)

    def _post_turn(self, turn_id="turn-1", message="怎么装 Redis？", session=None):
        resp = self._post("/v1/turns", {
            "turnId": turn_id,
            "harnessSessionId": session or ("hsess-" + turn_id),
            "snapshot": SNAPSHOT,
            "userMessage": message,
            "scopedToken": "",
            "gatewayBaseUrl": "http://127.0.0.1:1",
        })
        self.assertEqual(resp.status, 202)
        # keep-alive 契约：JSON 响应必须带 Content-Length
        self.assertIsNotNone(resp.headers.get("Content-Length"))

    def _read_sse_until_terminal(self, turn_id, last_event_id=None):
        req = urllib.request.Request(
            "http://127.0.0.1:%d/v1/turns/%s/events" % (self.port, turn_id))
        if last_event_id:
            req.add_header("Last-Event-ID", str(last_event_id))
        resp = urllib.request.urlopen(req, timeout=10)
        events = []
        frame = {}
        for raw in resp:
            line = raw.decode("utf-8").rstrip("\n")
            if line == "":
                if frame.get("event"):
                    events.append((int(frame.get("id", 0)), frame["event"],
                                   json.loads(frame.get("data", "{}"))))
                    if frame["event"] in app.TERMINAL_EVENTS:
                        return events
                frame = {}
            elif line.startswith("id:"):
                frame["id"] = line[3:].strip()
            elif line.startswith("event:"):
                frame["event"] = line[6:].strip()
            elif line.startswith("data:"):
                frame["data"] = line[5:].strip()
        return events

    def test_turn_lifecycle_event_sequence(self):
        self._post_turn("turn-seq")
        events = self._read_sse_until_terminal("turn-seq")
        types = [e[1] for e in events]
        self.assertEqual(types[0], "started")
        self.assertEqual(types[-1], "completed")
        self.assertGreater(types.count("token"), 0)
        completed = events[-1][2]
        self.assertIn("安装 Redis", completed["assistantMessage"])
        self.assertEqual(completed["finishReason"], rule_model.FINISH_STUB)
        # 序号从 1 连续
        self.assertEqual([e[0] for e in events], list(range(1, len(events) + 1)))

    def test_last_event_id_replays_buffer(self):
        self._post_turn("turn-replay")
        full = self._read_sse_until_terminal("turn-replay")
        replayed = self._read_sse_until_terminal("turn-replay", last_event_id=2)
        self.assertEqual(replayed, full[2:])

    def test_duplicate_turn_id_conflicts(self):
        self._post_turn("turn-dup")
        with self.assertRaises(urllib.error.HTTPError) as ctx:
            self._post_turn("turn-dup")
        self.assertEqual(ctx.exception.code, 409)

    def test_cancel_slow_turn(self):
        old_delay = app.TOKEN_DELAY_MS
        app.TOKEN_DELAY_MS = 150
        try:
            self._post_turn("turn-cancel")
            time.sleep(0.2)  # 让轮次进入 token 循环
            resp = self._post("/v1/turns/turn-cancel/cancel", {})
            self.assertEqual(resp.status, 200)
            events = self._read_sse_until_terminal("turn-cancel")
            self.assertEqual(events[-1][1], "cancelled")
        finally:
            app.TOKEN_DELAY_MS = old_delay

    def test_health_and_tools(self):
        health = json.loads(urllib.request.urlopen(
            "http://127.0.0.1:%d/health" % self.port, timeout=5).read())
        self.assertTrue(health["ok"])
        # P5 就绪字段：存储可写/恢复会话数/在跑轮次
        self.assertIn("storeWritable", health)
        self.assertIn("restoredSessions", health)
        self.assertIn("activeTurns", health)
        tools = json.loads(urllib.request.urlopen(
            "http://127.0.0.1:%d/v1/tools" % self.port, timeout=5).read())["tools"]
        self.assertEqual([t["name"] for t in tools], [
            "get_task_context", "get_recent_operations", "get_check_evidence"])
        self.assertTrue(all(t["readonly"] for t in tools))

    def test_terminal_outcomes_all_journaled(self):
        # P5：completed 与 cancelled 都落 JSONL（P3 只记 completed）
        self._post_turn("turn-jour-1", session="hsess-journal")
        self._read_sse_until_terminal("turn-jour-1")
        view = session_store.load_session("hsess-journal")
        self.assertEqual([t["status"] for t in view["turns"]], ["completed"])
        self.assertTrue(view["turns"][0]["answer"])

        old_delay = app.TOKEN_DELAY_MS
        app.TOKEN_DELAY_MS = 150
        try:
            self._post_turn("turn-jour-2", session="hsess-journal")
            time.sleep(0.2)
            self._post("/v1/turns/turn-jour-2/cancel", {})
            events = self._read_sse_until_terminal("turn-jour-2")
            self.assertEqual(events[-1][1], "cancelled")
        finally:
            app.TOKEN_DELAY_MS = old_delay
        view = session_store.load_session("hsess-journal")
        self.assertEqual([t["status"] for t in view["turns"]], ["completed", "cancelled"])

    def test_takeover_cancels_active_turn_of_same_session(self):
        # P5：同 session 新轮次受理 → 旧轮次被取消（runtime 清扫后重提问的场景）
        old_delay = app.TOKEN_DELAY_MS
        app.TOKEN_DELAY_MS = 150
        try:
            self._post_turn("turn-take-1", session="hsess-takeover")
            time.sleep(0.2)  # 旧轮次进入 token 循环
            self._post_turn("turn-take-2", session="hsess-takeover")
            events = self._read_sse_until_terminal("turn-take-1")
            self.assertEqual(events[-1][1], "cancelled")
            events2 = self._read_sse_until_terminal("turn-take-2")
            self.assertEqual(events2[-1][1], "completed")
        finally:
            app.TOKEN_DELAY_MS = old_delay


if __name__ == "__main__":
    unittest.main()
