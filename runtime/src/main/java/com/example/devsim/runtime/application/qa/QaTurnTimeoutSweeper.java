package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.infrastructure.QaTurnEntity;
import com.example.devsim.runtime.infrastructure.QaTurnRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 轮次超时清扫器（ADR-002 P5，RFC §17"Agent 超时→取消 turn，不影响任务"）：
 * 周期扫描超龄 RUNNING 轮次 → failed{QA_TURN_TIMEOUT} 事件 + CAS 落 FAILED +
 * best-effort 透传 sidecar 取消。吸收 P2 interim 的孤儿 RUNNING 兜底职责
 *（{@link QaTurnCommand} 的 5min begin 时清理保留为 UX 快路径）。
 *
 * 跳过有活事件缓冲的轮次：缓冲活着说明 runner 线程/启动恢复正在跑（恢复中
 * 的轮次 createdAt 很旧，不跳过会被误杀）；runner 线程横死但缓冲残留的活口
 * 由 sidecar 自身 turn 超时（QA_AGENT_TURN_TIMEOUT_MS）兜住。
 *
 * 并发安全：终态迁移全走 {@link QaTurnRepository#markTerminalIfRunning} CAS，
 * 与 complete/cancel/恢复并发时败者 no-op；缓冲已终态/已驱逐时 append 返回
 * null，同样安全。
 */
@Component
@Profile("!cli")
public class QaTurnTimeoutSweeper {

    private static final Logger log = LoggerFactory.getLogger(QaTurnTimeoutSweeper.class);

    private final QaTurnRepository turns;
    private final QaTurnEventRegistry registry;
    private final QaTurnCompleter completer;
    private final QaAgentHarness harness;
    private final Duration turnTimeout;

    public QaTurnTimeoutSweeper(QaTurnRepository turns, QaTurnEventRegistry registry,
                                QaTurnCompleter completer, QaAgentHarness harness,
                                @Value("${devsim.qa.turn-timeout:10m}") Duration turnTimeout) {
        this.turns = turns;
        this.registry = registry;
        this.completer = completer;
        this.harness = harness;
        this.turnTimeout = turnTimeout;
    }

    @Scheduled(fixedDelayString = "${devsim.qa.sweep-interval-ms:30000}")
    public void sweep() {
        List<QaTurnEntity> stale = turns.findByStatusAndCreatedAtBefore(
                QaTurnEntity.STATUS_RUNNING, Instant.now().minus(turnTimeout));
        for (QaTurnEntity turn : stale) {
            QaTurnEventRegistry.TurnBuffer buffer = registry.buffer(turn.getId());
            if (buffer != null && !buffer.isTerminal()) {
                continue; // 活执行/恢复中——runner 线程还活着，不归清扫器管
            }
            log.warn("QA turn {} exceeded turn-timeout {} (sweeper)", turn.getId(), turnTimeout);
            registry.append(turn.getId(), "failed",
                    Map.of("errorCode", "QA_TURN_TIMEOUT", "message", "轮次执行超时，请重新提问"));
            completer.failBestEffort(turn.getId(), "QA_TURN_TIMEOUT");
            try {
                harness.cancelTurn(turn.getId());
            } catch (RuntimeException e) {
                log.warn("harness cancelTurn failed for {}: {}", turn.getId(), e.getMessage());
            }
        }
    }
}
