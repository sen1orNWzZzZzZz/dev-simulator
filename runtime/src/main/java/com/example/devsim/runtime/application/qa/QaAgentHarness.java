package com.example.devsim.runtime.application.qa;

import java.util.UUID;

/**
 * 答疑 Agent 执行端口（ADR-002 D3）：Runtime 只依赖本接口与纯值 record，
 * 不依赖任何 Harness SDK 类型。P2 由 {@link StubQaAgentHarness} 进程内实现；
 * P3 换成 sidecar HTTP 实现（202+stream/cancel/EventSink 届时一并回归）。
 * EventSink 流式回调在 P2 有意省略（同步 stub 无中间事件可推）。
 */
public interface QaAgentHarness {

    /**
     * 执行一轮答疑。实现方必须保证：任何内部故障都以异常抛出（由调用方降级），
     * 不得触碰 DB 事务（本调用发生在事务外，D6/D7）。
     */
    QaTurnResult startTurn(QaTurnRequest request);

    HarnessHealth health();

    /** 实现标识（落 qa_turn.model_provider/model 作审计）。 */
    String provider();

    String model();

    /**
     * @param harnessSessionId 会话的随机 UUID（Agent 侧唯一标识，不含 user/task 主键）
     * @param snapshotJson     QaContextSnapshot v1 的确定性 JSON（LinkedHashMap 逐层构建）
     */
    record QaTurnRequest(UUID harnessSessionId, String snapshotJson, String userMessage) {
    }

    record QaTurnResult(String assistantMessage, String finishReason,
                        int promptTokens, int completionTokens) {
    }

    record HarnessHealth(boolean ok, String detail) {
    }
}
