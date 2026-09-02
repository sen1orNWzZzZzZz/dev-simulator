package com.example.devsim.runtime.application.qa;

import java.util.UUID;

/**
 * 答疑 Agent 执行端口（ADR-002 D3，RFC §6 形状）：Runtime 只依赖本接口与纯值
 * record，不依赖任何 Harness SDK 类型。P2 由 {@link StubQaAgentHarness} 进程内
 * 实现；P3 起由 HttpQaAgentHarness（qa-agent sidecar，自有 HTTP/事件协议）实现，
 * 两者经 devsim.qa.harness=stub|http 切换（stub 同时是熔断降级回退）。
 *
 * 事件经 {@link QaEventSink} 推送（started/token/tool-summary/completed/failed/
 * cancelled）；实现方必须保证：任何内部故障以 onFailed 事件或异常抛出收尾，
 * 不得触碰 DB 事务（本调用发生在事务外，D6/D7）。
 */
public interface QaAgentHarness {

    /** 发起一轮答疑（非阻塞语义：事件经 sink 推送，handle 立即返回）。 */
    QaTurnHandle startTurn(QaTurnRequest request, QaEventSink sink);

    /** 取消进行中的轮次（best-effort；sidecar 侧幂等）。 */
    void cancelTurn(UUID turnId);

    /** 会话关闭（实例终止/封存时调用；best-effort）。 */
    void closeSession(UUID harnessSessionId);

    HarnessHealth health();

    /** 实现标识（落 qa_turn.model_provider/model 作审计）。 */
    String provider();

    String model();

    /** sidecar 回调 Context Gateway 用的 Runtime 基址（容器视角）；stub 等进程内实现返回空。 */
    default String gatewayBaseUrl() {
        return "";
    }

    /**
     * @param harnessSessionId 会话的随机 UUID（Agent 侧唯一标识，不含 user/task 主键）
     * @param snapshotJson     QaContextSnapshot v1 的确定性 JSON（LinkedHashMap 逐层构建）
     * @param scopedToken      sidecar 回调 Context Gateway 的凭据（P3；仅存 hash 落库）
     * @param gatewayBaseUrl   sidecar 可达的 Runtime 网关基址（容器视角）
     */
    record QaTurnRequest(UUID turnId, UUID harnessSessionId, String snapshotJson, String userMessage,
                         String scopedToken, String gatewayBaseUrl) {
    }

    /**
     * @param provider/model 本轮实际服务方（P5：熔断回退轮次落 stub 真实值，而非
     *                      harness 静态标识——qa_turn.model_provider 的可审计性）
     */
    record QaTurnHandle(UUID turnId, String provider, String model) {
    }

    record QaTurnResult(String assistantMessage, String finishReason,
                        int promptTokens, int completionTokens) {
    }

    record HarnessHealth(boolean ok, String detail) {
    }
}
