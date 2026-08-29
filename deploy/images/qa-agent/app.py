"""qa-agent sidecar（ADR-002 P3，RFC §20 专用执行体）。

自有 HTTP/事件协议（离线契约，DeepSeek Harness SDK 处 Developer Preview 暂不依赖）：
  POST /v1/turns                 → 202 受理，后台线程执行轮次
  GET  /v1/turns/{id}/events     → SSE（started/token*/completed|failed|cancelled；
                                   Last-Event-ID 断线重放；15s 心跳注释行）
  POST /v1/turns/{id}/cancel     → 200，置取消标记（token 循环内生效）
  POST /v1/sessions/{id}/close   → 200，会话 JSONL 追加 closed 标记
  GET  /health                   → {"ok": true, "model": "rule-v1"}
  GET  /v1/tools                 → 三只读工具清单（只读证明面）

stdlib 约束（镜像零 pip 安装）：ThreadingHTTPServer + protocol_version="HTTP/1.1"；
JSON 响应必须带 Content-Length（否则 Java HttpClient keep-alive 挂起）；
SSE 响应不带 Content-Length、逐事件 flush。

环境变量：QA_AGENT_TOKEN_DELAY_MS（>0 时逐行细分 token + 间隔 sleep——cancel e2e
的确定性慢速钩子）、QA_AGENT_TURN_TIMEOUT_MS（单轮上限，默认 600000）、
QA_AGENT_STORE_DIR（会话 JSONL 目录，默认 /var/lib/qa-agent）、
QA_AGENT_PORT（默认 8091）。

tool-summary 事件不由本进程发——Runtime Context Gateway 在 qa_tool_audit 落库
同刻直接写入轮次事件缓冲（audit↔event 原子一致，协议少一条腿）。
"""

import json
import os
import threading
import time
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import session_store
from model_client import default_client
from rule_model import TOOLS

PORT = int(os.environ.get("QA_AGENT_PORT", "8091"))
TOKEN_DELAY_MS = int(os.environ.get("QA_AGENT_TOKEN_DELAY_MS", "0"))
TURN_TIMEOUT_MS = int(os.environ.get("QA_AGENT_TURN_TIMEOUT_MS", "600000"))
HEARTBEAT_SECONDS = 15

TERMINAL_EVENTS = ("completed", "failed", "cancelled")


class TurnState:
    """单轮状态：事件缓冲（真相源，seq 从 1）+ 取消标记 + 等待者条件变量。"""

    def __init__(self, turn_id, harness_session_id, snapshot, user_message,
                 scoped_token, gateway_base_url):
        self.turn_id = turn_id
        self.harness_session_id = harness_session_id
        self.snapshot = snapshot
        self.user_message = user_message
        self.scoped_token = scoped_token
        self.gateway_base_url = gateway_base_url
        self.events = []          # [(seq, type, payload_dict)]
        self.cancelled = False
        self.terminal = False
        self.cond = threading.Condition()
        self.started_at = time.monotonic()

    def emit(self, event_type, payload):
        with self.cond:
            self.events.append((len(self.events) + 1, event_type, payload))
            if event_type in TERMINAL_EVENTS:
                self.terminal = True
            self.cond.notify_all()


class TurnRegistry:
    def __init__(self):
        self._turns = {}
        self._lock = threading.Lock()

    def create(self, state):
        with self._lock:
            if state.turn_id in self._turns:
                return False
            self._turns[state.turn_id] = state
            return True

    def get(self, turn_id):
        with self._lock:
            return self._turns.get(turn_id)


REGISTRY = TurnRegistry()


def call_gateway(state):
    """返回 tool_caller(tool, args) -> data dict；工具失败向上抛（RuleModel 降级）。"""

    def caller(tool, args):
        url = state.gateway_base_url.rstrip("/") + "/internal/qa-context/tools/" + tool
        req = urllib.request.Request(
            url,
            data=json.dumps(args).encode("utf-8"),
            headers={
                "Content-Type": "application/json",
                "Authorization": "Bearer " + state.scoped_token,
            },
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=10) as resp:
            envelope = json.loads(resp.read().decode("utf-8"))
        return envelope.get("data") or {}

    return caller


def run_turn(state):
    """轮次执行线程：started → token*（段落/慢速逐行）→ completed|cancelled|failed。"""
    try:
        state.emit("started", {})
        client = default_client(call_gateway(state))
        sections, finish, prompt_tokens, completion_tokens = client.answer(
            state.snapshot, state.user_message)

        answer = "\n".join(sections)  # 终态文本与分片方式无关（与 stub 逐字一致）
        for section in sections:
            chunks = section.split("\n") if TOKEN_DELAY_MS > 0 else [section]
            for chunk in chunks:
                if state.cancelled:
                    state.emit("cancelled", {})
                    return
                if (time.monotonic() - state.started_at) * 1000 > TURN_TIMEOUT_MS:
                    state.emit("failed", {"errorCode": "QA_TURN_TIMEOUT",
                                          "message": "轮次执行超时"})
                    return
                state.emit("token", {"text": chunk})
                if TOKEN_DELAY_MS > 0:
                    time.sleep(TOKEN_DELAY_MS / 1000.0)
        session_store.append_turn(state.harness_session_id, {
            "turnId": state.turn_id,
            "userMessage": state.user_message,
            "answer": answer,
            "finishReason": finish,
        })
        state.emit("completed", {
            "assistantMessage": answer,
            "finishReason": finish,
            "promptTokens": prompt_tokens,
            "completionTokens": completion_tokens,
        })
    except Exception as e:  # 任何异常 → failed 事件（协议：终态必达）
        state.emit("failed", {"errorCode": "QA_AGENT_INTERNAL", "message": str(e)[:200]})


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"  # keep-alive 必需；同时强制我们写对 Content-Length

    def log_message(self, fmt, *args):  # 静音默认访问日志（容器 stdout 留给出错）
        pass

    # ---- 响应助手 ----

    def _json(self, status, body):
        payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(payload)))  # 必须：否则 Java 端挂起
        self.end_headers()
        self.wfile.write(payload)

    def _read_json(self):
        length = int(self.headers.get("Content-Length") or 0)
        if length <= 0:
            return {}
        return json.loads(self.rfile.read(length).decode("utf-8"))

    # ---- 路由 ----

    def do_GET(self):
        if self.path == "/health":
            self._json(200, {"ok": True, "model": default_client().name})
        elif self.path == "/v1/tools":
            self._json(200, {"tools": TOOLS})
        elif self.path.startswith("/v1/turns/") and self.path.endswith("/events"):
            turn_id = self.path[len("/v1/turns/"):-len("/events")]
            self._sse(turn_id)
        else:
            self._json(404, {"error": "not found"})

    def do_POST(self):
        if self.path == "/v1/turns":
            self._post_turn()
        elif self.path.startswith("/v1/turns/") and self.path.endswith("/cancel"):
            turn_id = self.path[len("/v1/turns/"):-len("/cancel")]
            self._cancel(turn_id)
        elif self.path.startswith("/v1/sessions/") and self.path.endswith("/close"):
            session_id = self.path[len("/v1/sessions/"):-len("/close")]
            session_store.close_session(session_id)
            self._json(200, {"closed": True})
        else:
            self._json(404, {"error": "not found"})

    # ---- 端点实现 ----

    def _post_turn(self):
        try:
            body = self._read_json()
        except Exception:
            self._json(400, {"error": "invalid json"})
            return
        required = ("turnId", "harnessSessionId", "snapshot", "userMessage")
        if any(not body.get(k) for k in required):
            self._json(400, {"error": "missing fields: %s" % ",".join(required)})
            return
        state = TurnState(
            turn_id=body["turnId"],
            harness_session_id=body["harnessSessionId"],
            snapshot=body.get("snapshot") or {},
            user_message=body["userMessage"],
            scoped_token=body.get("scopedToken", ""),
            gateway_base_url=body.get("gatewayBaseUrl", ""),
        )
        if not REGISTRY.create(state):
            self._json(409, {"error": "turn already exists"})
            return
        threading.Thread(target=run_turn, args=(state,), daemon=True).start()
        self._json(202, {"turnId": state.turn_id,
                         "eventsUrl": "/v1/turns/%s/events" % state.turn_id})

    def _sse(self, turn_id):
        state = REGISTRY.get(turn_id)
        if state is None:
            self._json(404, {"error": "turn not found"})
            return
        try:
            last_id = int(self.headers.get("Last-Event-ID") or 0)
        except ValueError:
            last_id = 0

        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream; charset=utf-8")
        self.send_header("Cache-Control", "no-cache")
        self.send_header("X-Accel-Buffering", "no")  # 反向代理部署时的防缓冲提示
        # SSE 无 Content-Length（流式）；逐事件 flush
        self.end_headers()

        next_seq = last_id + 1
        last_heartbeat = time.monotonic()
        while True:
            with state.cond:
                pending = [e for e in state.events if e[0] >= next_seq]
                if not pending and not state.terminal:
                    state.cond.wait(timeout=HEARTBEAT_SECONDS)
                    pending = [e for e in state.events if e[0] >= next_seq]
            for seq, event_type, payload in pending:
                frame = ("id: %d\nevent: %s\ndata: %s\n\n"
                         % (seq, event_type, json.dumps(payload, ensure_ascii=False)))
                try:
                    self.wfile.write(frame.encode("utf-8"))
                    self.wfile.flush()
                except (BrokenPipeError, ConnectionResetError):
                    return  # 客户端断开：缓冲仍在，Last-Event-ID 可重连
                next_seq = seq + 1
                if event_type in TERMINAL_EVENTS:
                    return
            if not pending:
                if state.terminal:
                    return  # 终态缓冲已全部重放完
                now = time.monotonic()
                if now - last_heartbeat >= HEARTBEAT_SECONDS:
                    try:
                        self.wfile.write(b": hb\n\n")
                        self.wfile.flush()
                    except (BrokenPipeError, ConnectionResetError):
                        return
                    last_heartbeat = now

    def _cancel(self, turn_id):
        state = REGISTRY.get(turn_id)
        if state is None:
            self._json(404, {"error": "turn not found"})
            return
        state.cancelled = True
        with state.cond:
            state.cond.notify_all()
        self._json(200, {"turnId": turn_id, "cancelled": True})


def main():
    server = ThreadingHTTPServer(("0.0.0.0", PORT), Handler)
    print("qa-agent listening on %d (token delay %d ms)" % (PORT, TOKEN_DELAY_MS), flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
