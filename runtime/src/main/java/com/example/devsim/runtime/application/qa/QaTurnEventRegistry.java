package com.example.devsim.runtime.application.qa;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 轮次事件注册中心（ADR-002 P3）：per-turn 事件缓冲是真相源（带序号，
 * Last-Event-ID 可重放），SseEmitter 风扇只读缓冲——send 失败即摘除，
 * 绝不阻塞轮次完成。缓冲区上限 512 条，溢出 → failed(QA_EVENT_OVERFLOW)。
 * 终态后保留 10 分钟供断线重连重放，随后驱逐（DB 已有终态结果）。
 *
 * 事件类型：started（runner 发，含 contextInfo）/ token / tool-summary
 * （Context Gateway 发，与 qa_tool_audit 同刻）/ completed / failed / cancelled。
 */
@Component
@Profile("!cli")
public class QaTurnEventRegistry {

    private static final Logger log = LoggerFactory.getLogger(QaTurnEventRegistry.class);

    /** SSE 显式超时（默认 30s 太短；单轮预算 10min）。 */
    public static final long EMITTER_TIMEOUT_MS = 10 * 60 * 1000L;
    private static final int MAX_EVENTS_PER_TURN = 512;
    private static final long TERMINAL_RETENTION_MS = 10 * 60 * 1000L;

    private final ObjectMapper mapper;
    private final Map<UUID, TurnBuffer> buffers = new ConcurrentHashMap<>();
    private final Map<UUID, List<SseEmitter>> emitters = new ConcurrentHashMap<>();

    public QaTurnEventRegistry(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /** TX-A 后注册缓冲（幂等：重挂场景已存在则复用）。 */
    public TurnBuffer createTurn(UUID turnId) {
        return buffers.computeIfAbsent(turnId, id -> new TurnBuffer());
    }

    public TurnBuffer buffer(UUID turnId) {
        return buffers.get(turnId);
    }

    /** 追加事件（分配序号、广播给已挂 emitter）；终态事件标记缓冲终止。 */
    public synchronized TurnEvent append(UUID turnId, String type, Map<String, Object> payload) {
        TurnBuffer buffer = buffers.get(turnId);
        if (buffer == null) {
            return null;
        }
        if (buffer.isTerminal()) {
            // 终态后丢弃迟到事件（如 cancel 后 harness 才回 completed）
            log.debug("late event {} dropped for terminal turn {}", type, turnId);
            return null;
        }
        if (buffer.events.size() >= MAX_EVENTS_PER_TURN) {
            TurnEvent overflow = doAppend(buffer, "failed",
                    Map.of("errorCode", "QA_EVENT_OVERFLOW", "message", "event buffer overflow"));
            buffer.terminate(Instant.now());
            broadcast(turnId, overflow);
            completeEmitters(turnId);
            return overflow;
        }
        TurnEvent event = doAppend(buffer, type, payload);
        if (isTerminal(type)) {
            buffer.terminate(Instant.now());
            broadcast(turnId, event);
            // 终态后主动关闭实时风扇——否则慢速轮次（http harness）下 SSE 连接
            // 会挂到 emitter 超时（终态重放路径在 attach 内已 complete）
            completeEmitters(turnId);
            return event;
        }
        broadcast(turnId, event);
        return event;
    }

    private void completeEmitters(UUID turnId) {
        List<SseEmitter> current = emitters.remove(turnId);
        if (current == null) {
            return;
        }
        for (SseEmitter emitter : current) {
            try {
                emitter.complete();
            } catch (RuntimeException ignored) {
                // 已断开的连接：complete 失败无碍
            }
        }
    }

    private TurnEvent doAppend(TurnBuffer buffer, String type, Map<String, Object> payload) {
        return buffer.add(type, writeJson(payload));
    }

    /** 挂接 SSE：先重放 lastEventId 之后的缓冲事件，再注册实时风扇。 */
    public SseEmitter attach(UUID turnId, long lastEventId) {
        TurnBuffer buffer = buffers.get(turnId);
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);
        emitter.onCompletion(() -> detach(turnId, emitter));
        emitter.onTimeout(() -> detach(turnId, emitter));
        emitter.onError(e -> detach(turnId, emitter));
        if (buffer != null) {
            List<TurnEvent> replay;
            synchronized (buffer) {
                replay = buffer.events.stream().filter(e -> e.seq() > lastEventId).toList();
                if (!buffer.terminal) {
                    emitters.computeIfAbsent(turnId, id -> new CopyOnWriteArrayList<>()).add(emitter);
                }
            }
            for (TurnEvent event : replay) {
                if (!send(turnId, emitter, event)) {
                    break; // 连接已死，detach 由 send 处理
                }
            }
            if (buffer.terminal) {
                emitter.complete();
            }
        }
        return emitter;
    }

    /** harness 事件汇实现：写入缓冲即完成（真相源），广播是 best-effort。 */
    public QaEventSink sinkFor(UUID turnId) {
        return new QaEventSink() {
            @Override
            public void onStarted() {
                // started 由 runner 在快照就绪后统一发（带 contextInfo）；harness 侧的忽略
            }

            @Override
            public void onToken(String text) {
                append(turnId, "token", Map.of("text", text));
            }

            @Override
            public void onCompleted(QaAgentHarness.QaTurnResult result) {
                append(turnId, "completed", Map.of(
                        "assistantMessage", result.assistantMessage(),
                        "finishReason", result.finishReason(),
                        "promptTokens", result.promptTokens(),
                        "completionTokens", result.completionTokens()));
            }

            @Override
            public void onFailed(String errorCode, String message) {
                append(turnId, "failed", Map.of("errorCode", errorCode, "message", message));
            }

            @Override
            public void onCancelled() {
                append(turnId, "cancelled", Map.of());
            }
        };
    }

    /** Context Gateway 工具调用（qa_tool_audit 落库同刻发）。 */
    public void toolSummary(UUID turnId, String tool, String decision, String resourceScope,
                            Integer resultSize) {
        append(turnId, "tool-summary", Map.of(
                "tool", tool,
                "decision", decision,
                "resourceScope", resourceScope == null ? "" : resourceScope,
                "resultSize", resultSize == null ? 0 : resultSize));
    }

    private void broadcast(UUID turnId, TurnEvent event) {
        List<SseEmitter> current = emitters.get(turnId);
        if (current == null) {
            return;
        }
        for (SseEmitter emitter : current) {
            send(turnId, emitter, event);
        }
    }

    private boolean send(UUID turnId, SseEmitter emitter, TurnEvent event) {
        try {
            emitter.send(SseEmitter.event().id(String.valueOf(event.seq()))
                    .name(event.type()).data(event.payloadJson()));
            return true;
        } catch (IOException | IllegalStateException e) {
            detach(turnId, emitter); // 慢/死连接摘除，不影响轮次
            return false;
        }
    }

    private void detach(UUID turnId, SseEmitter emitter) {
        List<SseEmitter> current = emitters.get(turnId);
        if (current != null) {
            current.remove(emitter);
        }
    }

    /** 心跳：防代理/浏览器杀闲置 SSE；顺带驱逐终态超龄缓冲。 */
    @Scheduled(fixedDelay = 15_000)
    public void heartbeatAndSweep() {
        emitters.forEach((turnId, list) -> {
            for (SseEmitter emitter : list) {
                try {
                    emitter.send(SseEmitter.event().comment("hb"));
                } catch (Exception e) {
                    detach(turnId, emitter);
                }
            }
        });
        long cutoff = System.currentTimeMillis() - TERMINAL_RETENTION_MS;
        buffers.entrySet().removeIf(e -> {
            TurnBuffer b = e.getValue();
            if (b.terminal && b.terminalAt != null && b.terminalAt.toEpochMilli() < cutoff) {
                emitters.remove(e.getKey());
                return true;
            }
            return false;
        });
    }

    private static boolean isTerminal(String type) {
        return "completed".equals(type) || "failed".equals(type) || "cancelled".equals(type);
    }

    private String writeJson(Map<String, Object> payload) {
        try {
            return mapper.writeValueAsString(payload);
        } catch (Exception e) {
            return "{\"serializationError\":true}";
        }
    }

    public record TurnEvent(long seq, String type, String payloadJson) {
    }

    /** 单轮缓冲：事件列表（序号从 1）+ 终态标记。synchronized 保护。 */
    public static final class TurnBuffer {
        private final List<TurnEvent> events = new java.util.ArrayList<>();
        private boolean terminal;
        private Instant terminalAt;

        synchronized TurnEvent add(String type, String payloadJson) {
            TurnEvent event = new TurnEvent(events.size() + 1L, type, payloadJson);
            events.add(event);
            return event;
        }

        synchronized void terminate(Instant at) {
            this.terminal = true;
            this.terminalAt = at;
        }

        public synchronized boolean isTerminal() {
            return terminal;
        }

        public synchronized List<TurnEvent> events() {
            return List.copyOf(events);
        }
    }
}
