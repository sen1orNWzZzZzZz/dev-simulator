"""会话存储（ADR-002 D9）：每 harnessSessionId 一个追加式 JSONL 文件，
落在命名卷 devsim-qa-sessions:/var/lib/qa-agent——与任务实例卷/网络完全隔离。
P5 起兼具回放恢复读路径：load_session/load_all 逐行重放 JSONL 重建会话视图
（坏行跳过容错）；进程内不加索引（P3 规模无需）。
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
    """追加一条轮次记录（P5 起全终态落盘：turnId/userMessage/status/.../ts）。"""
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


def load_session(harness_session_id):
    """重放单个会话 JSONL → {"turns": [...], "closed": bool}（P5 恢复读路径）。
    坏行跳过容错；P3 旧记录只在成功时落盘且无 status 字段，按 completed 兼容。
    文件不存在返回空视图。读不加锁——append-only 写入与逐行读并发安全（读到
    略旧视图可接受，启动恢复场景本就无并发写）。"""
    path = _path(harness_session_id)
    turns = []
    closed = False
    if not os.path.isfile(path):
        return {"turns": turns, "closed": closed}
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            try:
                record = json.loads(line)
            except ValueError:
                print("session_store: skip corrupt line in %s" % path, flush=True)
                continue
            if record.get("closed"):
                closed = True
            else:
                record.setdefault("status", "completed")
                turns.append(record)
    return {"turns": turns, "closed": closed}


def load_all():
    """启动恢复：重放 STORE_DIR 全部会话文件 → {harnessSessionId: 会话视图}。"""
    sessions = {}
    for name in session_files():
        sessions[name[:-len(".jsonl")]] = load_session(name[:-len(".jsonl")])
    return sessions
