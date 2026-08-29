package com.example.devsim.runtime.application.qa;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QaTurnEventRegistry：缓冲为真相源——序号连续、Last-Event-ID 重放语义、
 * 512 溢出 → QA_EVENT_OVERFLOW 终止、终态后迟到事件丢弃。
 */
class QaTurnEventRegistryTest {

    private QaTurnEventRegistry registry;
    private UUID turnId;

    @BeforeEach
    void setUp() {
        registry = new QaTurnEventRegistry(new ObjectMapper());
        turnId = UUID.randomUUID();
        registry.createTurn(turnId);
    }

    @Test
    void eventsAreSequencedFromOne() {
        registry.append(turnId, "started", Map.of());
        registry.append(turnId, "token", Map.of("text", "a"));
        registry.append(turnId, "token", Map.of("text", "b"));

        var events = registry.buffer(turnId).events();
        assertThat(events).extracting(QaTurnEventRegistry.TurnEvent::seq)
                .containsExactly(1L, 2L, 3L);
        assertThat(events).extracting(QaTurnEventRegistry.TurnEvent::type)
                .containsExactly("started", "token", "token");
    }

    @Test
    void terminalEventMarksBufferTerminalAndDropsLateEvents() {
        registry.append(turnId, "started", Map.of());
        registry.append(turnId, "cancelled", Map.of());
        assertThat(registry.buffer(turnId).isTerminal()).isTrue();

        // cancel 后 harness 才回 completed：迟到事件丢弃（单终态保证）
        assertThat(registry.append(turnId, "completed", Map.of())).isNull();
        assertThat(registry.buffer(turnId).events()).hasSize(2);
    }

    @Test
    void overflowTerminatesWithEventOverflow() {
        for (int i = 0; i < 512; i++) {
            registry.append(turnId, "token", Map.of("text", "t" + i));
        }
        assertThat(registry.buffer(turnId).isTerminal()).isFalse();

        registry.append(turnId, "token", Map.of("text", "one-too-many"));

        var buffer = registry.buffer(turnId);
        assertThat(buffer.isTerminal()).isTrue();
        var last = buffer.events().get(buffer.events().size() - 1);
        assertThat(last.type()).isEqualTo("failed");
        assertThat(last.payloadJson()).contains("QA_EVENT_OVERFLOW");
    }

    @Test
    void appendOnUnknownTurnIsNoop() {
        assertThat(registry.append(UUID.randomUUID(), "token", Map.of("text", "x"))).isNull();
    }

    @Test
    void sinkForMapsHarnessEventsToBuffer() {
        QaEventSink sink = registry.sinkFor(turnId);
        sink.onStarted(); // harness 侧 started 被忽略（runner 统一发带 contextInfo 的）
        sink.onToken("片段");
        sink.onCompleted(new QaAgentHarness.QaTurnResult("全文", "STUB", 1, 2));

        var events = registry.buffer(turnId).events();
        assertThat(events).extracting(QaTurnEventRegistry.TurnEvent::type)
                .containsExactly("token", "completed");
        assertThat(events.get(1).payloadJson())
                .contains("\"assistantMessage\":\"全文\"")
                .contains("\"finishReason\":\"STUB\"");
    }

    @Test
    void attachReplaysAndCompletesTerminalBuffer() {
        registry.append(turnId, "started", Map.of());
        registry.append(turnId, "token", Map.of("text", "a"));
        registry.append(turnId, "completed", Map.of("assistantMessage", "a", "finishReason", "STUB",
                "promptTokens", 0, "completionTokens", 0));

        // 终态缓冲挂接：重放后即 complete（不注册实时风扇）
        var emitter = registry.attach(turnId, 0);
        assertThat(emitter).isNotNull();
        // 再次 attach 带 Last-Event-ID 也不会抛
        assertThat(registry.attach(turnId, 2)).isNotNull();
    }

    @Test
    void toolSummaryAppendsTypedEvent() {
        registry.toolSummary(turnId, "get_recent_operations", "ALLOW", "instance:x", 128);

        var events = registry.buffer(turnId).events();
        assertThat(events).hasSize(1);
        assertThat(events.get(0).type()).isEqualTo("tool-summary");
        assertThat(events.get(0).payloadJson())
                .contains("get_recent_operations").contains("ALLOW").contains("instance:x");
    }
}
