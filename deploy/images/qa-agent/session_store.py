"""会话存储（ADR-002 D9）：每 harnessSessionId 一个追加式 JSONL 文件，
落在命名卷 devsim-qa-sessions:/var/lib/qa-agent——与任务实例卷/网络完全隔离，
P5 回放恢复的数据源。append-only，进程内不加索引（P3 规模无需）。
"""

import json
import os
import threading
import time

STORE_DIR = os.environ.get("QA_AGENT_STORE_DIR", "/var/lib/qa-agent")

_lock = threading.Lock()


def _path(harness_session_id):
    # harnessSessionId 是 Runtime 生成的 UUID，直接作文件名；拒绝路径穿越兜底
    safe = "".join(c for c in str(harness_session_id) if c.isalnum() or c == "-")
    return os.path.join(STORE_DIR, safe + ".jsonl")


def append_turn(harness_session_id, record):
    """追加一条轮次记录（turnId/userMessage/answer/finishReason/ts）。"""
    record = dict(record)
    record["ts"] = time.time()
    with _lock:
        os.makedirs(STORE_DIR, exist_ok=True)
        with open(_path(harness_session_id), "a", encoding="utf-8") as f:
            f.write(json.dumps(record, ensure_ascii=False) + "\n")


def close_session(harness_session_id):
    append_turn(harness_session_id, {"closed": True})


def session_files():
    """当前已知的 harnessSessionId 文件列表（e2e 隔离断言用）。"""
    if not os.path.isdir(STORE_DIR):
        return []
    return sorted(f for f in os.listdir(STORE_DIR) if f.endswith(".jsonl"))
