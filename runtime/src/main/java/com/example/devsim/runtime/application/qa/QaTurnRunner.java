package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.infrastructure.QaSessionEntity;
import com.example.devsim.runtime.infrastructure.QaSessionRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.shared.error.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 轮次执行器（ADR-002 P3，事务外）：在 qa-turn- 线程上跑完整轮次——
 * 构建快照 → 发 started（含 contextInfo，前端可解释性标签数据源）→
 * harness.startTurn（对 HttpQaAgentHarness 是阻塞消费 sidecar SSE，线程
 * 生命周期 == 轮次生命周期）→ 按终态事件走 TX-B（complete/fail/cancel）。
 *
 * 任何异常 → failed 事件 + TX-B FAILED（D7：答疑故障不波及主链路）。
 * 事件真相源是 {@link QaTurnEventRegistry} 缓冲，本类不产生额外状态。
 */
@Component
@Profile("!cli")
public class QaTurnRunner {

    private static final Logger log = LoggerFactory.getLogger(QaTurnRunner.class);

    /** Runtime 宿主机基址注入 sidecar 的网关地址（容器视角由 harness 实现方覆盖）。 */
    public static final String GATEWAY_PATH = "/internal/qa-context/tools/";

    private final TaskInstanceRepository instances;
    private final QaSessionRepository sessions;
    private final QaContextSnapshotBuilder snapshotBuilder;
    private final QaAgentHarness harness;
    private final QaTurnEventRegistry registry;
    private final QaTurnCompleter completer;
    private final QaOutputGuard outputGuard;

    public QaTurnRunner(TaskInstanceRepository instances, QaSessionRepository sessions,
                        QaContextSnapshotBuilder snapshotBuilder, QaAgentHarness harness,
                        QaTurnEventRegistry registry, QaTurnCompleter completer,
                        QaOutputGuard outputGuard) {
        this.instances = instances;
        this.sessions = sessions;
        this.snapshotBuilder = snapshotBuilder;
        this.harness = harness;
        this.registry = registry;
        this.completer = completer;
        this.outputGuard = outputGuard;
    }

    public void run(UUID turnId, UUID qaSessionId, UUID instanceId, String stepKey,
                    String message, String scopedToken) {
        try {
            TaskInstanceEntity instance = instances.findById(instanceId).orElseThrow();
            QaSessionEntity session = sessions.findById(qaSessionId).orElseThrow();
            QaContextSnapshotBuilder.BuiltSnapshot snapshot =
                    snapshotBuilder.build(instance, session, stepKey);
            registry.append(turnId, "started", startedPayload(snapshot));

            // 捕获终态结果的 tee：registry sink 负责事件流，这里拿结构化结果走 TX-B；
            // 输出 guard 在 onCompleted 拦截（P4：泄漏内容不进事件流、不落库）
            TerminalCapture capture = new TerminalCapture(registry.sinkFor(turnId), registry, turnId,
                    outputGuard, snapshot.withheldHintContents());
            long startedNanos = System.nanoTime();
            harness.startTurn(new QaAgentHarness.QaTurnRequest(turnId, session.getHarnessSessionId(),
                    snapshot.json(), message, scopedToken, gatewayBaseUrl(instance)), capture);
            long latencyMs = (System.nanoTime() - startedNanos) / 1_000_000;

            if (capture.guardRules != null) {
                log.warn("QA turn {} blocked by output guard: {}", turnId, capture.guardRules);
                completer.failGuardBlocked(turnId, capture.guardRules);
            } else if (capture.result != null) {
                completer.complete(turnId, snapshot, capture.result, latencyMs,
                        harness.provider(), harness.model());
            } else if (capture.failedCode != null) {
                completer.failBestEffort(turnId, capture.failedCode);
            } else if (capture.cancelled) {
                completer.cancel(turnId);
            } else {
                // harness 返回但无终态事件——协议违约；但本地取消（cancelTurn 强关流）
                // 也走这条路返回。取消端点已先落终态（缓冲终态后 append 被丢弃返回
                // null），此时静默收尾，不再回写 FAILED 覆盖 CANCELLED
                QaTurnEventRegistry.TurnEvent appended = registry.append(turnId, "failed",
                        Map.of("errorCode", "QA_PROTOCOL_ERROR", "message", "no terminal event"));
                if (appended == null) {
                    log.debug("QA turn {} already terminal (local cancel), skip protocol-error failback",
                            turnId);
                } else {
                    log.warn("harness returned without terminal event for turn {}", turnId);
                    completer.failBestEffort(turnId, "QA_PROTOCOL_ERROR");
                }
            }
        } catch (ApiException e) {
            log.warn("QA turn {} aborted ({}): {}", turnId, e.code(), e.getMessage());
            registry.append(turnId, "failed",
                    Map.of("errorCode", e.code(), "message", String.valueOf(e.getMessage())));
            failQuietly(turnId, e.code());
        } catch (RuntimeException e) {
            log.warn("QA turn {} failed", turnId, e);
            registry.append(turnId, "failed", Map.of("errorCode", "QA_HARNESS_ERROR",
                    "message", "答疑暂时不可用，请稍后再试"));
            failQuietly(turnId, "QA_HARNESS_ERROR");
        }
    }

    /** sidecar 视角的网关基址：http harness 用配置注入（容器网络），stub 用不到。 */
    private String gatewayBaseUrl(TaskInstanceEntity instance) {
        return harness instanceof HttpQaAgentHarness http ? http.gatewayBaseUrl() : "";
    }

    private Map<String, Object> startedPayload(QaContextSnapshotBuilder.BuiltSnapshot snapshot) {
        Map<String, Object> payload = new LinkedHashMap<>();
        Map<String, Object> contextInfo = new LinkedHashMap<>();
        contextInfo.put("activityCount", snapshot.activityCount());
        contextInfo.put("latestCheckSummary", snapshot.latestCheckSummary());
        contextInfo.put("fromCursor", snapshot.fromCursor());
        contextInfo.put("toCursor", snapshot.toCursor());
        contextInfo.put("truncated", snapshot.truncated());
        payload.put("contextInfo", contextInfo);
        return payload;
    }

    private void failQuietly(UUID turnId, String errorCode) {
        try {
            completer.failBestEffort(turnId, errorCode);
        } catch (RuntimeException e) {
            log.warn("Failed to mark QA turn {} failed: {}", turnId, e.getMessage());
        }
    }

    /** 终态捕获 tee：透传事件到 registry sink，同时留结构化结果；completed 先过输出 guard。 */
    private static final class TerminalCapture implements QaEventSink {
        private final QaEventSink delegate;
        private final QaTurnEventRegistry registry;
        private final UUID turnId;
        private final QaOutputGuard guard;
        private final List<String> withheldHintContents;
        private QaAgentHarness.QaTurnResult result;
        private String failedCode;
        private boolean cancelled;
        private String guardRules;

        TerminalCapture(QaEventSink delegate, QaTurnEventRegistry registry, UUID turnId,
                        QaOutputGuard guard, List<String> withheldHintContents) {
            this.delegate = delegate;
            this.registry = registry;
            this.turnId = turnId;
            this.guard = guard;
            this.withheldHintContents = withheldHintContents;
        }

        @Override
        public void onStarted() {
            delegate.onStarted();
        }

        @Override
        public void onToken(String text) {
            delegate.onToken(text);
        }

        @Override
        public void onCompleted(QaAgentHarness.QaTurnResult result) {
            List<String> hits = guard.scan(result.assistantMessage(), withheldHintContents);
            if (!hits.isEmpty()) {
                // P4 输出策略命中（RFC §17）：泄漏的 completed 不进事件流，以 failed 收口
                this.guardRules = String.join(",", hits);
                registry.append(turnId, "failed", Map.of(
                        "errorCode", QaOutputGuard.ERROR_POLICY_BLOCK,
                        "message", QaOutputGuard.POLICY_BLOCK_MESSAGE,
                        "policyBlock", true));
                return;
            }
            this.result = result;
            delegate.onCompleted(result);
        }

        @Override
        public void onFailed(String errorCode, String message) {
            this.failedCode = errorCode;
            delegate.onFailed(errorCode, message);
        }

        @Override
        public void onCancelled() {
            this.cancelled = true;
            delegate.onCancelled();
        }
    }
}
