package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.infrastructure.QaSessionEntity;
import com.example.devsim.runtime.infrastructure.QaTurnEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.shared.error.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 答疑门面（ADR-002 P2，对齐 CheckEngine 门面模式）：TX-A（QaTurnCommand）
 * 提交 RUNNING 轮次 → 事务外构建快照 + 调 harness（D6/D7：DB 事务内不触碰
 * Agent/网络）→ TX-B（QaTurnCompleter）回写终态。
 *
 * 故障降级（D7）：harness/快照异常 → 轮次置 FAILED（best-effort）后抛
 * QA_UNAVAILABLE，答疑链路故障永不波及 check/terminal/状态机。
 * 本类有意不加 @Transactional——事务边界在 Command/Completer 内。
 */
@Service
@Profile("!cli")
public class QaTurnService {

    private static final Logger log = LoggerFactory.getLogger(QaTurnService.class);

    private final TaskInstanceRepository instances;
    private final QaSessionService sessionService;
    private final QaTurnCommand turnCommand;
    private final QaTurnCompleter turnCompleter;
    private final QaContextSnapshotBuilder snapshotBuilder;
    private final QaAgentHarness harness;

    public QaTurnService(TaskInstanceRepository instances, QaSessionService sessionService,
                         QaTurnCommand turnCommand, QaTurnCompleter turnCompleter,
                         QaContextSnapshotBuilder snapshotBuilder, QaAgentHarness harness) {
        this.instances = instances;
        this.sessionService = sessionService;
        this.turnCommand = turnCommand;
        this.turnCompleter = turnCompleter;
        this.snapshotBuilder = snapshotBuilder;
        this.harness = harness;
    }

    /** 提问（同步 200；P2 偏差见 ADR-002 P2 注记：202+stream 随 P3 回归）。 */
    public QaTurnView ask(UUID instanceId, String userId, String commandId,
                          String stepKey, String message) {
        QaTurnCommand.BeginOutcome begin = turnCommand.begin(instanceId, userId, commandId, stepKey, message);
        if (begin.replayed()) {
            // 幂等重放：返回原轮次；contextInfo 无从重建（窗口已消费），前端按 null 处理
            return toView(begin.turn(), true, null);
        }

        QaTurnEntity turn = begin.turn();
        try {
            TaskInstanceEntity instance = instances.findById(instanceId).orElseThrow();
            QaContextSnapshotBuilder.BuiltSnapshot snapshot =
                    snapshotBuilder.build(instance, begin.session(), stepKey);
            long startedNanos = System.nanoTime();
            QaAgentHarness.QaTurnResult result = harness.startTurn(
                    new QaAgentHarness.QaTurnRequest(
                            begin.session().getHarnessSessionId(), snapshot.json(), message));
            long latencyMs = (System.nanoTime() - startedNanos) / 1_000_000;
            QaTurnEntity completed = turnCompleter.complete(
                    turn.getId(), snapshot, result, latencyMs, harness.provider(), harness.model());
            return toView(completed, false, QaContextInfo.from(snapshot));
        } catch (ApiException e) {
            failQuietly(turn.getId(), "QA_SNAPSHOT_ERROR");
            throw e;
        } catch (RuntimeException e) {
            log.warn("QA harness failed for turn {}: {}", turn.getId(), e.getMessage());
            failQuietly(turn.getId(), "QA_HARNESS_ERROR");
            throw new ApiException("QA_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE,
                    "答疑暂时不可用，请稍后再试", null);
        }
    }

    /** 会话视图（P2 仅属主；未提问过返回 sessionId=null 的空会话，200 而非 404）。 */
    public QaSessionView sessionView(UUID instanceId, String userId) {
        TaskInstanceEntity instance = instances.findById(instanceId)
                .orElseThrow(() -> ApiException.notFound("TASK_STATE_NOT_FOUND", "Instance not found: " + instanceId));
        if (userId != null && !instance.getUserId().equals(userId)) {
            throw ApiException.notFound("TASK_STATE_NOT_FOUND", "Instance not found: " + instanceId);
        }
        return sessionService.sessionFor(instance)
                .map(session -> toSessionView(session, sessionService.listTurns(session)))
                .orElseGet(() -> new QaSessionView(null, null, QaPolicy.VERSION, List.of()));
    }

    private void failQuietly(UUID turnId, String errorCode) {
        try {
            turnCompleter.failBestEffort(turnId, errorCode);
        } catch (RuntimeException e) {
            log.warn("Failed to mark QA turn {} failed: {}", turnId, e.getMessage());
        }
    }

    private static QaTurnView toView(QaTurnEntity turn, boolean replayed, QaContextInfo contextInfo) {
        return new QaTurnView(turn.getId(), turn.getQaSessionId(), turn.getStatus(),
                turn.getAssistantMessage(), turn.getFinishReason(), replayed,
                contextInfo, turn.getCreatedAt());
    }

    private static QaSessionView toSessionView(QaSessionEntity session, List<QaTurnEntity> turns) {
        List<QaMessageView> messages = new ArrayList<>();
        for (QaTurnEntity turn : turns) {
            messages.add(new QaMessageView("user", turn.getUserMessage(), turn.getCreatedAt()));
            if (turn.getAssistantMessage() != null) {
                messages.add(new QaMessageView("assistant", turn.getAssistantMessage(),
                        turn.getCompletedAt() == null ? turn.getCreatedAt() : turn.getCompletedAt()));
            }
        }
        return new QaSessionView(session.getId(), session.getStatus(),
                session.getAgentPolicyVersion(), messages);
    }

    /** 可解释性标签数据（RFC §15："已参考最近 N 条操作、最近一次检查：xxx"）。 */
    public record QaContextInfo(int activityCount, String latestCheckSummary,
                                long fromCursor, long toCursor, boolean truncated) {
        static QaContextInfo from(QaContextSnapshotBuilder.BuiltSnapshot snapshot) {
            return new QaContextInfo(snapshot.activityCount(), snapshot.latestCheckSummary(),
                    snapshot.fromCursor(), snapshot.toCursor(), snapshot.truncated());
        }
    }

    public record QaTurnView(UUID turnId, UUID qaSessionId, String status, String assistantMessage,
                             String finishReason, boolean replayed, QaContextInfo contextInfo,
                             Instant createdAt) {
    }

    public record QaMessageView(String role, String content, Instant at) {
    }

    public record QaSessionView(UUID sessionId, String status, String policyVersion,
                                List<QaMessageView> messages) {
    }
}
