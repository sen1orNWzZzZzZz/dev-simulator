package com.example.devsim.runtime.application.qa;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 熔断 + 静态 hints 降级（ADR-002 P5，RFC §17"模型/LLM Gateway 不可用 →
 * 熔断并退回静态 hints"）：http 模式下的 @Primary harness——sidecar 为主、
 * stub（确定性模板 + 作者提示）为降级兜底。
 *
 * 熔断语义：
 * - 只统计 startTurn 路径的连接类失败（{@link #CONNECTION_FAILURES}）；
 *   health() 探测不计数（前端轮询会抖动熔断器）
 * - 连续失败达阈值开断，冷却期内新轮次直接走 stub（mid-turn 断流不重路由——
 *   token 已流出，轮次按既有 FAILED 语义收口）
 * - 冷却期满后下一次真实轮次为半开试探：成功闭合，失败重新开断
 * - 降级轮次经 handle.provider/model 落 stub 真实值（qa_turn 可审计）
 *
 * 降级时 health() 返回 ok=true + degraded 说明：静态 hints 就是服务本身，
 * 前端 available 语义不变（零改动）。
 */
@Component
@Profile("!cli")
@Primary
@ConditionalOnProperty(name = "devsim.qa.harness", havingValue = "http")
public class ResilientQaAgentHarness implements ResumableQaAgentHarness {

    private static final Logger log = LoggerFactory.getLogger(ResilientQaAgentHarness.class);

    /** 计入熔断的失败码（连接/流断类；策略拦截 QA_POLICY_BLOCK 不经过这里）。 */
    private static final Set<String> CONNECTION_FAILURES =
            Set.of("QA_UNAVAILABLE", "QA_HARNESS_DISCONNECTED", "QA_HARNESS_ERROR");

    private final ResumableQaAgentHarness primary;
    private final QaAgentHarness fallback;
    private final int failureThreshold;
    private final long cooldownMs;
    private final Clock clock;

    private final AtomicInteger consecutiveFailures = new AtomicInteger();
    private volatile long openedAtMs; // 0 = 闭合

    @Autowired // 双构造（测试用 Clock 构造）必须显式指定候选，否则 Spring 回落无参构造
    public ResilientQaAgentHarness(HttpQaAgentHarness primary, ObjectMapper mapper,
                                   @Value("${devsim.qa.breaker.failure-threshold:3}") int failureThreshold,
                                   @Value("${devsim.qa.breaker.cooldown-ms:60000}") long cooldownMs) {
        this(primary, new StubQaAgentHarness(mapper), failureThreshold, cooldownMs, Clock.systemUTC());
    }

    /** 测试用：可控时钟 + 可替换主/备。 */
    ResilientQaAgentHarness(ResumableQaAgentHarness primary, QaAgentHarness fallback,
                            int failureThreshold, long cooldownMs, Clock clock) {
        this.primary = primary;
        this.fallback = fallback;
        this.failureThreshold = failureThreshold;
        this.cooldownMs = cooldownMs;
        this.clock = clock;
    }

    @Override
    public QaTurnHandle startTurn(QaTurnRequest request, QaEventSink sink) {
        if (circuitOpen()) {
            log.warn("QA circuit open, serving turn {} via static hints (stub fallback)",
                    request.turnId());
            return fallback.startTurn(request, sink);
        }
        try {
            return primary.startTurn(request, new FailureCountingSink(sink));
        } catch (RuntimeException e) {
            // 未走 sink 的异常同样计一次（runner 会收口为 QA_HARNESS_ERROR）
            recordFailure(request.turnId(), e.getClass().getSimpleName());
            throw e;
        }
    }

    @Override
    public QaTurnHandle resumeTurn(UUID turnId, QaEventSink sink) {
        if (circuitOpen()) {
            // 熔断开断时恢复无从谈起——sidecar 不可达，显式 LOST
            sink.onFailed("QA_TURN_LOST", "轮次已不可恢复，请重新提问");
            return new QaTurnHandle(turnId, primary.provider(), primary.model());
        }
        return primary.resumeTurn(turnId, sink);
    }

    @Override
    public void cancelTurn(UUID turnId) {
        primary.cancelTurn(turnId); // 按 turnId 寻址 sidecar，best-effort
    }

    @Override
    public void closeSession(UUID harnessSessionId) {
        primary.closeSession(harnessSessionId);
    }

    @Override
    public HarnessHealth health() {
        if (circuitOpen()) {
            return new HarnessHealth(true, "degraded: circuit open, serving static hints");
        }
        return primary.health();
    }

    @Override
    public String provider() {
        return primary.provider();
    }

    @Override
    public String model() {
        return primary.model();
    }

    @Override
    public String gatewayBaseUrl() {
        return primary.gatewayBaseUrl();
    }

    private boolean circuitOpen() {
        long opened = openedAtMs;
        if (opened == 0) {
            return false;
        }
        if (clock.millis() - opened >= cooldownMs) {
            log.info("QA circuit half-open: next turn is a trial");
            return false; // 半开：放行一次真实轮次试探（成败由 sink 计数裁决）
        }
        return true;
    }

    private void recordFailure(UUID turnId, String cause) {
        int failures = consecutiveFailures.incrementAndGet();
        if (failures >= failureThreshold && openedAtMs == 0) {
            openedAtMs = clock.millis();
            log.warn("QA circuit OPENED after {} consecutive failures (last turn {}, cause {})",
                    failures, turnId, cause);
        } else if (failures >= failureThreshold) {
            openedAtMs = clock.millis(); // 半开试探失败：重新开断并刷新冷却
            log.warn("QA circuit re-opened (trial turn {} failed: {})", turnId, cause);
        }
    }

    private void recordSuccess() {
        if (consecutiveFailures.getAndSet(0) > 0 || openedAtMs != 0) {
            openedAtMs = 0;
            log.info("QA circuit closed (turn succeeded)");
        }
    }

    /** 终态事件 tee：连接类失败计数（每轮次至多计一次——postTurn 与 consumeEvents
     * 可能对同一逻辑失败各报一次）、成功终态清零；事件本身原样透传。 */
    private final class FailureCountingSink implements QaEventSink {
        private final QaEventSink delegate;
        private boolean failureCounted; // 单 runner 线程驱动，无需原子

        private FailureCountingSink(QaEventSink delegate) {
            this.delegate = delegate;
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
        public void onCompleted(QaTurnResult result) {
            recordSuccess();
            delegate.onCompleted(result);
        }

        @Override
        public void onFailed(String errorCode, String message) {
            if (!failureCounted && CONNECTION_FAILURES.contains(errorCode)) {
                failureCounted = true;
                recordFailure(null, errorCode);
            }
            delegate.onFailed(errorCode, message);
        }

        @Override
        public void onCancelled() {
            recordSuccess(); // 流活着走完取消语义 = sidecar 可达
            delegate.onCancelled();
        }
    }
}
