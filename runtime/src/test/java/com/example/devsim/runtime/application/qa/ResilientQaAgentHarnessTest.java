package com.example.devsim.runtime.application.qa;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ResilientQaAgentHarness（ADR-002 P5）：阈值连败开断 → 新轮次走 stub（handle
 * 带 stub 标识）；冷却后半开试探成功闭合/失败重开；mid-turn 失败不重路由；
 * 开断时 health 降级文案 + resume LOST；成功清零连败。
 */
class ResilientQaAgentHarnessTest {

    private static final int THRESHOLD = 3;
    private static final long COOLDOWN_MS = 60_000;

    /** 手动拨针时钟（同 QaRateLimiterTest 技法）。 */
    private static final class MutableClock extends Clock {
        private final AtomicLong millis;

        private MutableClock(long epochMilli) {
            this.millis = new AtomicLong(epochMilli);
        }

        void advance(long ms) {
            millis.addAndGet(ms);
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    private ResumableQaAgentHarness primary;
    private ResilientQaAgentHarness resilient;
    private MutableClock clock;

    @BeforeEach
    void setUp() {
        primary = mock(ResumableQaAgentHarness.class);
        when(primary.provider()).thenReturn("qa-agent-sidecar");
        when(primary.model()).thenReturn("rule-v1");
        when(primary.health()).thenReturn(new QaAgentHarness.HarnessHealth(true, "ok"));
        clock = new MutableClock(1_000_000); // 非零起点：openedAtMs 用 0 作"闭合"哨兵
        resilient = new ResilientQaAgentHarness(primary,
                new StubQaAgentHarness(new ObjectMapper()), THRESHOLD, COOLDOWN_MS, clock);
    }

    private static QaAgentHarness.QaTurnRequest request() {
        return new QaAgentHarness.QaTurnRequest(UUID.randomUUID(), UUID.randomUUID(),
                "{\"currentStep\":null}", "怎么弄？", "", "http://gateway.test");
    }

    private void primaryFails(String errorCode) {
        // doAnswer：when(...) 重桩会先真实触发旧 answer（参数为 null → NPE）
        org.mockito.Mockito.doAnswer(inv -> {
            ((QaEventSink) inv.getArgument(1)).onFailed(errorCode, "x");
            return new QaAgentHarness.QaTurnHandle(
                    UUID.randomUUID(), "qa-agent-sidecar", "rule-v1");
        }).when(primary).startTurn(any(), any());
    }

    private void primaryCompletes() {
        org.mockito.Mockito.doAnswer(inv -> {
            QaEventSink sink = inv.getArgument(1);
            sink.onToken("真回答");
            sink.onCompleted(new QaAgentHarness.QaTurnResult("真回答", "STUB", 0, 0));
            return new QaAgentHarness.QaTurnHandle(
                    UUID.randomUUID(), "qa-agent-sidecar", "rule-v1");
        }).when(primary).startTurn(any(), any());
    }

    @Test
    void opensAfterThresholdAndFallsBackToStub() {
        primaryFails("QA_UNAVAILABLE");
        for (int i = 0; i < THRESHOLD; i++) {
            CollectingQaEventSink sink = new CollectingQaEventSink();
            resilient.startTurn(request(), sink);
            assertThat(sink.failedCode()).isEqualTo("QA_UNAVAILABLE");
        }

        // 开断后：不再触碰 primary，直接 stub 静态 hints 兜底
        CollectingQaEventSink sink = new CollectingQaEventSink();
        QaAgentHarness.QaTurnHandle handle = resilient.startTurn(request(), sink);
        verify(primary, times(THRESHOLD)).startTurn(any(), any());
        assertThat(handle.provider()).isEqualTo(StubQaAgentHarness.PROVIDER);
        assertThat(sink.failedCode()).isNull();
        assertThat(sink.result()).isNotNull(); // stub 确定性回答
        assertThat(resilient.health().detail()).contains("degraded");
        assertThat(resilient.health().ok()).isTrue(); // 静态 hints 可用 = 服务可用
    }

    @Test
    void halfOpenTrialSuccessClosesCircuit() {
        primaryFails("QA_HARNESS_DISCONNECTED");
        for (int i = 0; i < THRESHOLD; i++) {
            resilient.startTurn(request(), new CollectingQaEventSink());
        }
        clock.advance(COOLDOWN_MS);

        primaryCompletes(); // 半开试探成功
        CollectingQaEventSink trial = new CollectingQaEventSink();
        resilient.startTurn(request(), trial);
        assertThat(trial.result()).isNotNull();

        // 闭合后持续走 primary
        resilient.startTurn(request(), new CollectingQaEventSink());
        verify(primary, times(THRESHOLD + 2)).startTurn(any(), any());
    }

    @Test
    void halfOpenTrialFailureReopens() {
        primaryFails("QA_UNAVAILABLE");
        for (int i = 0; i < THRESHOLD; i++) {
            resilient.startTurn(request(), new CollectingQaEventSink());
        }
        clock.advance(COOLDOWN_MS);

        resilient.startTurn(request(), new CollectingQaEventSink()); // 试探失败 → 重开
        verify(primary, times(THRESHOLD + 1)).startTurn(any(), any());

        // 冷却期内继续走 stub
        QaAgentHarness.QaTurnHandle handle = resilient.startTurn(request(), new CollectingQaEventSink());
        assertThat(handle.provider()).isEqualTo(StubQaAgentHarness.PROVIDER);
        verify(primary, times(THRESHOLD + 1)).startTurn(any(), any());
    }

    @Test
    void midTurnFailureDoesNotRerouteToStub() {
        // mid-turn 断流：轮次按既有 FAILED 收口，不重路由（token 已流出）
        primaryFails("QA_HARNESS_DISCONNECTED");
        CollectingQaEventSink sink = new CollectingQaEventSink();
        resilient.startTurn(request(), sink);
        assertThat(sink.failedCode()).isEqualTo("QA_HARNESS_DISCONNECTED");
        assertThat(sink.result()).isNull();
    }

    @Test
    void successResetsConsecutiveFailures() {
        primaryFails("QA_UNAVAILABLE");
        resilient.startTurn(request(), new CollectingQaEventSink());
        resilient.startTurn(request(), new CollectingQaEventSink());
        primaryCompletes();
        resilient.startTurn(request(), new CollectingQaEventSink()); // 成功清零
        primaryFails("QA_UNAVAILABLE");
        resilient.startTurn(request(), new CollectingQaEventSink());
        resilient.startTurn(request(), new CollectingQaEventSink());

        // 2 + 2 但未连续 3 次 → 未开断，本轮仍走 primary
        verify(primary, times(5)).startTurn(any(), any());
        assertThat(resilient.health().detail()).doesNotContain("degraded");
    }

    @Test
    void resumeTurnUnderOpenCircuitYieldsLost() {
        primaryFails("QA_UNAVAILABLE");
        for (int i = 0; i < THRESHOLD; i++) {
            resilient.startTurn(request(), new CollectingQaEventSink());
        }

        CollectingQaEventSink sink = new CollectingQaEventSink();
        resilient.resumeTurn(UUID.randomUUID(), sink);

        assertThat(sink.failedCode()).isEqualTo("QA_TURN_LOST");
        verify(primary, never()).resumeTurn(any(), any());
    }
}
