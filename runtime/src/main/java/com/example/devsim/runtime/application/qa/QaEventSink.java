package com.example.devsim.runtime.application.qa;

/**
 * 答疑轮次事件汇（ADR-002 P3）：harness 经此推送流式事件。
 * 事件序号由 sink 实现方分配（QaTurnEventRegistry 缓冲即真相源，
 * SseEmitter 风扇只读缓冲——发送失败摘除，不得阻塞轮次完成）。
 *
 * tool-summary 不由 harness 发出：sidecar 回调 Context Gateway 时，
 * 网关落 qa_tool_audit 的同事务内直接写入事件缓冲（audit↔event 原子一致）。
 */
public interface QaEventSink {

    void onStarted();

    /** 答案分片（stub/规则模型按段落发出；真实模型按 token）。 */
    void onToken(String text);

    /** 终态：成功。 */
    void onCompleted(QaAgentHarness.QaTurnResult result);

    /** 终态：失败（errorCode 落 qa_turn.error_code）。 */
    void onFailed(String errorCode, String message);

    /** 终态：用户取消。 */
    void onCancelled();
}
