package com.example.devsim.runtime.application.qa;

import java.util.UUID;

/**
 * 可恢复的 harness（ADR-002 P5）：Runtime 重启后 DB 里的 RUNNING 轮次不置
 * QA_TURN_LOST，而是重挂 sidecar 侧仍在跑的轮次事件流续走（Last-Event-ID=0
 * 全量重放进重建的本地缓冲）。sidecar 侧轮次已遗忘（404）时实现方必须以
 * onFailed(QA_TURN_LOST) 收口。
 *
 * stub 是进程内实现、重启即全灭，不实现本接口——恢复服务对 stub 直接落 LOST。
 */
public interface ResumableQaAgentHarness extends QaAgentHarness {

    /** 重挂已存在的 sidecar 轮次流（不重发 POST）；阻塞至终态（同 startTurn 语义）。 */
    QaTurnHandle resumeTurn(UUID turnId, QaEventSink sink);
}
