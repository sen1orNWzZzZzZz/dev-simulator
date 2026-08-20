#!/usr/bin/env python3
"""M2-3 WS 鉴权验证：无 token 拒握手、他人实例拒绝、属主/讲师放行。"""
import json
import urllib.request

import websocket

API = "http://localhost:18090"
WS = "ws://localhost:18090"


def login(u, p):
    req = urllib.request.Request(f"{API}/api/auth/login", method="POST",
                                 data=json.dumps({"username": u, "password": p}).encode(),
                                 headers={"Content-Type": "application/json"})
    return json.load(urllib.request.urlopen(req))["data"]["token"]


def api(method, path, token, body=None):
    req = urllib.request.Request(f"{API}{path}", method=method,
                                 data=json.dumps(body).encode() if body else None,
                                 headers={"Authorization": f"Bearer {token}",
                                          "Content-Type": "application/json"})
    return json.load(urllib.request.urlopen(req))["data"]


def try_ws(path, token):
    """Returns 'open' or the close reason."""
    try:
        ws = websocket.create_connection(f"{WS}{path}?token={token}", timeout=5)
    except Exception as e:
        return f"handshake-rejected: {e}"
    try:
        ws.settimeout(3)
        # 事件通道打开后无首帧；若被 POLICY_VIOLATION 关掉，recv 返回空帧（close 帧语义）
        msg = ws.recv()
        if msg == "" or msg == b"":
            return "closed: close-frame"
        return f"open (first frame: {msg[:40]})"
    except websocket.WebSocketTimeoutException:
        return "open"
    except Exception as e:
        return f"closed: {e}"
    finally:
        ws.close()


student = login("student", "student123")
author = login("author", "author123")
instructor = login("instructor", "instructor123")

# 学生启动一个实例（复用已发布的 redis 任务）
catalog = json.load(urllib.request.urlopen(f"{API}/api/tasks"))["data"]
release_id = catalog[0]["releaseId"]
view = api("POST", "/api/task-instances", student,
           {"releaseId": release_id})
instance_id = view["instanceId"]
# 等待 RUNNING（终端要求 RUNNING；事件通道无此要求）
import time
for _ in range(60):
    status = api("GET", f"/api/task-instances/{instance_id}", student)["status"]
    if status == "RUNNING":
        break
    time.sleep(2)
assert status == "RUNNING", status
print(f"instance={instance_id} RUNNING")

results = []
results.append(("events 无 token 拒握手", "handshake-rejected" in try_ws(f"/ws/task-events/{instance_id}", "")))
results.append(("events 属主放行", try_ws(f"/ws/task-events/{instance_id}", student) == "open"))
results.append(("events 讲师放行（观察）", try_ws(f"/ws/task-events/{instance_id}", instructor) == "open"))
results.append(("events 作者（非属主非观察角色）拒绝", "closed" in try_ws(f"/ws/task-events/{instance_id}", author), try_ws(f"/ws/task-events/{instance_id}", author)))
results.append(("terminal 属主放行", try_ws(f"/ws/terminal/{instance_id}", student).startswith("open"), ""))
results.append(("terminal 讲师拒绝（只读角色无 PTY）", "closed" in try_ws(f"/ws/terminal/{instance_id}", instructor), try_ws(f"/ws/terminal/{instance_id}", instructor)))

api("POST", f"/api/task-instances/{instance_id}/terminate", student)

failed = [name for name, ok, *_ in results if not ok]
for name, ok, *detail in results:
    print(("  OK  " if ok else "  FAIL ") + name + (f"  [{detail[0]}]" if detail and detail[0] else ""))
print(f"\nws-matrix: {len(results) - len(failed)} passed, {len(failed)} failed")
raise SystemExit(1 if failed else 0)
