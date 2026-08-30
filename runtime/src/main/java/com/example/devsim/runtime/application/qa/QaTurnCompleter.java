package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.infrastructure.QaSessionRepository;
import com.example.devsim.runtime.infrastructure.QaTurnEntity;
import com.example.devsim.runtime.infrastructure.QaTurnRepository;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * ADR-002 P2 事务 B：轮次终态回写。harness 调用（事务外）结束后，
 * 在本短事务内回写 COMPLETED/FAILED + 快照 hash + cursor 窗口 +
 * 会话消费进度（lastActivityCursor/lastTurnAt）。
 */
@Service
@Profile("!cli")
public class QaTurnCompleter {

    private final QaTurnRepository turns;
    private final QaSessionRepository sessions;

    public QaTurnCompleter(QaTurnRepository turns, QaSessionRepository sessions) {
        this.turns = turns;
        this.sessions = sessions;
    }

    /** 成功回写；轮次已非 RUNNING（如被并发清理）时跳过，返回库里最新状态。 */
    @Transactional
    public QaTurnEntity complete(UUID turnId, QaContextSnapshotBuilder.BuiltSnapshot snapshot,
                                 QaAgentHarness.QaTurnResult result, long latencyMs,
                                 String modelProvider, String model) {
        QaTurnEntity turn = turns.findById(turnId).orElseThrow();
        if (!QaTurnEntity.STATUS_RUNNING.equals(turn.getStatus())) {
            return turn;
        }
        turn.complete(result.assistantMessage(), snapshot.sha256(),
                snapshot.fromCursor(), snapshot.toCursor(), snapshot.effectiveLevel().yaml(),
                modelProvider, model, result.finishReason(),
                result.promptTokens(), result.completionTokens(), latencyMs);
        turns.save(turn);
        sessions.findById(turn.getQaSessionId()).ifPresent(session -> {
            session.recordTurn(snapshot.toCursor());
            sessions.save(session);
        });
        return turn;
    }

    /** 失败回写（best-effort 由调用方保证 catch）：harness/快照异常时把轮次置 FAILED。 */
    @Transactional
    public void failBestEffort(UUID turnId, String errorCode) {
        // 条件更新：与 cancel 并发时原子裁决，败者 0 行即 no-op（无乐观锁互踩）
        turns.markTerminalIfRunning(turnId, QaTurnEntity.STATUS_FAILED, errorCode, Instant.now());
    }

    /** 输出 guard 命中（ADR-002 P4）：FAILED(QA_POLICY_BLOCK) + 规则 ID 落 guard_rule。 */
    @Transactional
    public void failGuardBlocked(UUID turnId, String guardRule) {
        turns.markGuardBlockedIfRunning(turnId, QaOutputGuard.ERROR_POLICY_BLOCK, guardRule,
                Instant.now());
    }

    /** 取消回写（ADR-002 P3）：RUNNING→CANCELLED；已终态跳过并返回当前状态。 */
    @Transactional
    public QaTurnEntity cancel(UUID turnId) {
        turns.markTerminalIfRunning(turnId, QaTurnEntity.STATUS_CANCELLED, null, Instant.now());
        return turns.findById(turnId).orElseThrow();
    }
}
