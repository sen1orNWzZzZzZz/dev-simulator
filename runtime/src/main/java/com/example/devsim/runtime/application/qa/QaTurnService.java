package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.infrastructure.QaSessionEntity;
import com.example.devsim.runtime.infrastructure.QaTurnEntity;
import com.example.devsim.runtime.infrastructure.QaTurnRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.shared.error.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;

/**
 * 答疑门面（ADR-002 P3）：TX-A（QaTurnCommand，含 scoped token 签发）→
 * 提交 qa-turn- 线程池异步执行（QaTurnRunner：快照 → harness → TX-B）→
 * 立即 202。终态重放 200（原轮次）；同 commandId 命中 RUNNING 轮次 → 202
 * 同 streamUrl 重挂；执行器拒收 → failBestEffort + 503 QA_BUSY。
 * 本类有意不加 @Transactional——事务边界在 Command/Completer 内（D6/D7）。
 */
@Service
@Profile("!cli")
public class QaTurnService {

    private static final Logger log = LoggerFactory.getLogger(QaTurnService.class);

    private final TaskInstanceRepository instances;
    private final QaTurnRepository turns;
    private final QaSessionService sessionService;
    private final QaTurnCommand turnCommand;
    private final QaTurnCompleter turnCompleter;
    private final QaTurnRunner runner;
    private final QaTurnEventRegistry registry;
    private final QaAgentHarness harness;
    private final ThreadPoolTaskExecutor executor;
    private final QaRateLimiter rateLimiter;

    public QaTurnService(TaskInstanceRepository instances, QaTurnRepository turns,
                         QaSessionService sessionService, QaTurnCommand turnCommand,
                         QaTurnCompleter turnCompleter, QaTurnRunner runner,
                         QaTurnEventRegistry registry, QaAgentHarness harness,
                         ThreadPoolTaskExecutor qaTurnExecutor, QaRateLimiter rateLimiter) {
        this.instances = instances;
        this.turns = turns;
        this.sessionService = sessionService;
        this.turnCommand = turnCommand;
        this.turnCompleter = turnCompleter;
        this.runner = runner;
        this.registry = registry;
        this.harness = harness;
        this.executor = qaTurnExecutor;
        this.rateLimiter = rateLimiter;
    }

    /** 提问：新建轮次 202；终态重放 200；RUNNING 重放 202 重挂。 */
    public AskOutcome ask(UUID instanceId, String userId, String commandId,
                          String stepKey, String message) {
        // P5 限流：TX-A 前预检（429 不进事务）；仅新轮次受理后计数
        rateLimiter.checkUser(userId);
        rateLimiter.checkSession(instanceId);
        QaTurnCommand.BeginOutcome begin = turnCommand.begin(instanceId, userId, commandId, stepKey, message);
        QaTurnEntity turn = begin.turn();
        if (begin.replayed()) {
            if (QaTurnEntity.STATUS_RUNNING.equals(turn.getStatus())) {
                return AskOutcome.accepted(accepted(instanceId, begin.session(), turn));
            }
            return AskOutcome.replay(toView(turn));
        }
        rateLimiter.record(userId, instanceId);

        registry.createTurn(turn.getId());
        try {
            executor.execute(() -> runner.run(turn.getId(), begin.session().getId(),
                    instanceId, stepKey, message, begin.scopedToken()));
        } catch (RejectedExecutionException e) {
            // TX-A 已提交 RUNNING 行，必须落终态再放行 503
            failQuietly(turn.getId(), "QA_BUSY");
            throw new ApiException("QA_BUSY", HttpStatus.SERVICE_UNAVAILABLE,
                    "答疑队列已满，请稍后再试", null);
        }
        return AskOutcome.accepted(accepted(instanceId, begin.session(), turn));
    }

    /** 挂接 SSE（owner 校验 + 轮次归属校验 + Last-Event-ID 重放）。 */
    public SseEmitter attachEvents(UUID instanceId, UUID turnId, String userId, long lastEventId) {
        loadOwned(instanceId, userId);
        QaTurnEntity turn = turns.findById(turnId)
                .filter(t -> sessionService.sessionFor(loadOwned(instanceId, userId))
                        .map(s -> s.getId().equals(t.getQaSessionId())).orElse(false))
                .orElseThrow(() -> ApiException.notFound("QA_TURN_NOT_FOUND", "Turn not found: " + turnId));
        QaTurnEventRegistry.TurnBuffer buffer = registry.buffer(turnId);
        if (buffer != null) {
            return registry.attach(turnId, lastEventId);
        }
        // 缓冲已驱逐（终态超龄）或运行时重启：终态轮次从 DB 一次性回放。
        // RUNNING 但无缓冲：P5 起启动恢复（QaTurnRecoveryService）已在 Web 就绪前
        // 建好缓冲，走到这里仅剩 stub 模式/sidecar 已遗忘/恢复失败的漏网——
        // 落 QA_TURN_LOST 并一次性 failed（终态兜底语义）
        SseEmitter emitter = new SseEmitter(QaTurnEventRegistry.EMITTER_TIMEOUT_MS);
        try {
            if (QaTurnEntity.STATUS_RUNNING.equals(turn.getStatus())) {
                turnCompleter.failBestEffort(turnId, "QA_TURN_LOST");
                emitOnce(emitter, 1, "failed",
                        Map.of("errorCode", "QA_TURN_LOST", "message", "轮次执行已中断，请重新提问"));
            } else if (QaTurnEntity.STATUS_COMPLETED.equals(turn.getStatus())) {
                emitOnce(emitter, 1, "completed", Map.of(
                        "assistantMessage", turn.getAssistantMessage() == null ? "" : turn.getAssistantMessage(),
                        "finishReason", turn.getFinishReason() == null ? "" : turn.getFinishReason(),
                        "promptTokens", turn.getPromptTokens() == null ? 0 : turn.getPromptTokens(),
                        "completionTokens", turn.getCompletionTokens() == null ? 0 : turn.getCompletionTokens()));
            } else if (QaTurnEntity.STATUS_CANCELLED.equals(turn.getStatus())) {
                emitOnce(emitter, 1, "cancelled", Map.of());
            } else {
                emitOnce(emitter, 1, "failed", Map.of(
                        "errorCode", turn.getErrorCode() == null ? "QA_HARNESS_ERROR" : turn.getErrorCode(),
                        "message", "答疑暂时不可用，请稍后再试"));
            }
        } finally {
            emitter.complete();
        }
        return emitter;
    }

    /** 取消（同步 200 返回结果状态；sidecar 取消 best-effort 透传）。 */
    public Map<String, Object> cancelTurn(UUID instanceId, UUID turnId, String userId) {
        loadOwned(instanceId, userId);
        QaTurnEntity turn = turns.findById(turnId)
                .filter(t -> sessionService.sessionFor(instances.findById(instanceId).orElseThrow())
                        .map(s -> s.getId().equals(t.getQaSessionId())).orElse(false))
                .orElseThrow(() -> ApiException.notFound("QA_TURN_NOT_FOUND", "Turn not found: " + turnId));
        if (QaTurnEntity.STATUS_RUNNING.equals(turn.getStatus())) {
            // 先落终态（事件流 cancelled + DB CAS），再断 harness 连接——顺序反过来
            // 会留出竞态窗口：runner 被关流唤醒时轮次仍 RUNNING，被误判为"无终态
            // 协议违约"抢着置 FAILED（P4 回归实测：cancel 返回 FAILED/QA_HARNESS_ERROR）
            registry.append(turnId, "cancelled", Map.of());
            turn = turnCompleter.cancel(turnId);
            try {
                harness.cancelTurn(turnId);
            } catch (RuntimeException e) {
                log.warn("harness cancelTurn failed for {}: {}", turnId, e.getMessage());
            }
        }
        return Map.of("turnId", turnId.toString(), "status", turn.getStatus());
    }

    /** 会话视图（P2 仅属主；P3 起带 available——harness 不健康时前端隐藏输入，§17）。 */
    public QaSessionView sessionView(UUID instanceId, String userId) {
        TaskInstanceEntity instance = loadOwned(instanceId, userId);
        boolean available = harnessAvailable();
        return sessionService.sessionFor(instance)
                .map(session -> new QaSessionView(session.getId(), session.getStatus(),
                        session.getAgentPolicyVersion(), available,
                        toMessages(sessionService.listTurns(session))))
                .orElseGet(() -> new QaSessionView(null, null, QaPolicy.VERSION, available, List.of()));
    }

    private boolean harnessAvailable() {
        try {
            return harness.health().ok();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private QaTurnAccepted accepted(UUID instanceId, QaSessionEntity session, QaTurnEntity turn) {
        return new QaTurnAccepted(session.getId(), turn.getId(),
                "/api/task-instances/" + instanceId + "/qa/turns/" + turn.getId() + "/events");
    }

    private TaskInstanceEntity loadOwned(UUID instanceId, String userId) {
        TaskInstanceEntity instance = instances.findById(instanceId)
                .orElseThrow(() -> ApiException.notFound("TASK_STATE_NOT_FOUND", "Instance not found: " + instanceId));
        if (userId != null && !instance.getUserId().equals(userId)) {
            throw ApiException.notFound("TASK_STATE_NOT_FOUND", "Instance not found: " + instanceId);
        }
        com.example.devsim.runtime.application.TaskRuntimeService.assertTenantVisible(instance);
        return instance;
    }

    private void failQuietly(UUID turnId, String errorCode) {
        try {
            turnCompleter.failBestEffort(turnId, errorCode);
        } catch (RuntimeException e) {
            log.warn("Failed to mark QA turn {} failed: {}", turnId, e.getMessage());
        }
    }

    private static void emitOnce(SseEmitter emitter, long seq, String type, Map<String, Object> payload) {
        try {
            emitter.send(SseEmitter.event().id(String.valueOf(seq)).name(type).data(payload));
        } catch (Exception e) {
            // 连接已死：一次性回放没有重试价值
        }
    }

    private static QaTurnView toView(QaTurnEntity turn) {
        return new QaTurnView(turn.getId(), turn.getQaSessionId(), turn.getStatus(),
                turn.getAssistantMessage(), turn.getFinishReason(), true, null, turn.getCreatedAt());
    }

    private static List<QaMessageView> toMessages(List<QaTurnEntity> turns) {
        List<QaMessageView> messages = new ArrayList<>();
        for (QaTurnEntity turn : turns) {
            messages.add(new QaMessageView("user", turn.getUserMessage(), turn.getCreatedAt()));
            if (turn.getAssistantMessage() != null) {
                messages.add(new QaMessageView("assistant", turn.getAssistantMessage(),
                        turn.getCompletedAt() == null ? turn.getCreatedAt() : turn.getCompletedAt()));
            }
        }
        return messages;
    }

    /** 可解释性标签数据（RFC §15）；P3 起经 started 事件 contextInfo 下发。 */
    public record QaContextInfo(int activityCount, String latestCheckSummary,
                                long fromCursor, long toCursor, boolean truncated) {
    }

    public record QaTurnView(UUID turnId, UUID qaSessionId, String status, String assistantMessage,
                             String finishReason, boolean replayed, QaContextInfo contextInfo,
                             Instant createdAt) {
    }

    /** 202 应答体：streamUrl 供 EventSource 挂接（contextInfo 在 started 事件里）。 */
    public record QaTurnAccepted(UUID qaSessionId, UUID turnId, String streamUrl) {
    }

    public record QaMessageView(String role, String content, Instant at) {
    }

    public record QaSessionView(UUID sessionId, String status, String policyVersion,
                                boolean available, List<QaMessageView> messages) {
    }

    /** ask 结果二态：replay=200 终态重放；accepted=202 异步执行/重挂。 */
    public record AskOutcome(QaTurnView replayedView, QaTurnAccepted accepted) {
        static AskOutcome replay(QaTurnView view) {
            return new AskOutcome(view, null);
        }

        static AskOutcome accepted(QaTurnAccepted body) {
            return new AskOutcome(null, body);
        }

        public boolean isReplay() {
            return replayedView != null;
        }
    }
}
