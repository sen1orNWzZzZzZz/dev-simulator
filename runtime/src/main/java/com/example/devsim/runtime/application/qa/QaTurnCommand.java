package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.infrastructure.QaSessionEntity;
import com.example.devsim.runtime.infrastructure.QaTurnEntity;
import com.example.devsim.runtime.infrastructure.QaTurnRepository;
import com.example.devsim.runtime.infrastructure.StepInstanceRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.shared.error.ApiException;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * ADR-002 P2 事务 A：答疑轮次接收。短事务内完成——属主守卫（404）、
 * session 懒创建、commandId 幂等判定（终态重放）、孤儿 RUNNING 清理、
 * 新建 RUNNING 轮次并以本事务提交（RUNNING 行必须对其他事务可见，
 * 部分唯一索引 uk_qa_turn_active 的 409 保护才成立——单事务方案下
 * 并发 insert 会阻塞后重检通过，形同虚设）。
 *
 * 崩溃着陆态（有意为之）：本事务提交后若 JVM 崩溃，轮次停在 RUNNING；
 * P5 起由 QaTurnTimeoutSweeper（超时清扫）与 QaTurnRecoveryService（启动
 * 恢复）正式兜底；此处保留 {@link #ORPHAN_THRESHOLD} 的 begin 时清理作
 * UX 快路径（不必等清扫周期）。
 */
@Service
@Profile("!cli")
public class QaTurnCommand {

    /** 孤儿 RUNNING 轮次认定阈值（begin 时清理的 UX 快路径；正式兜底在 P5 清扫器）。 */
    static final Duration ORPHAN_THRESHOLD = Duration.ofMinutes(5);

    private final TaskInstanceRepository instances;
    private final StepInstanceRepository steps;
    private final QaTurnRepository turns;
    private final QaSessionService sessionService;
    private final QaScopedTokenService scopedTokens;

    public QaTurnCommand(TaskInstanceRepository instances, StepInstanceRepository steps,
                         QaTurnRepository turns, QaSessionService sessionService,
                         QaScopedTokenService scopedTokens) {
        this.instances = instances;
        this.steps = steps;
        this.turns = turns;
        this.sessionService = sessionService;
        this.scopedTokens = scopedTokens;
    }

    /**
     * @return 新建的活动轮次（replayed=false），或命中幂等键的既有轮次（replayed=true，
     *         由门面直接组装重放响应，不产生任何写入）
     */
    @Transactional
    public BeginOutcome begin(UUID instanceId, String userId, String commandId,
                              String stepKey, String message) {
        TaskInstanceEntity instance = loadOwned(instanceId, userId);
        QaSessionEntity session = sessionService.getOrCreate(instance);

        if (stepKey != null
                && steps.findByTaskInstanceIdAndStepKey(instanceId, stepKey).isEmpty()) {
            throw ApiException.badRequest("QA_STEP_UNKNOWN",
                    "Step " + stepKey + " not in instance " + instanceId);
        }

        var replay = turns.findByQaSessionIdAndCommandId(session.getId(), commandId);
        if (replay.isPresent()) {
            // 终态 → 门面 200 幂等重放；仍 RUNNING → 门面 202 让客户端重挂 SSE（非冲突）
            return new BeginOutcome(session, replay.get(), null, true);
        }

        turns.findByQaSessionIdAndStatus(session.getId(), QaTurnEntity.STATUS_RUNNING)
                .ifPresent(active -> {
                    if (active.getCreatedAt().isBefore(Instant.now().minus(ORPHAN_THRESHOLD))) {
                        // CAS 迁移（不用实体写）：与清扫器/runner 终态回写并发时
                        // 避免乐观锁互踩（P3 确立的 markTerminalIfRunning 范式）
                        turns.markTerminalIfRunning(active.getId(), QaTurnEntity.STATUS_FAILED,
                                "QA_TURN_ORPHANED", Instant.now());
                    } else {
                        throw inProgress(session, active);
                    }
                });

        QaTurnEntity turn = new QaTurnEntity(
                UUID.randomUUID(), session.getTenantId(), session.getId(), commandId, stepKey,
                message, QaPolicy.VERSION);
        // scoped token 与轮次同事务生效（P3：sidecar 回调网关的唯一凭据）
        String scopedToken = scopedTokens.issue(turn);
        try {
            // saveAndFlush：让 uk_qa_turn_active / uk_qa_turn_command 冲突在本事务内暴露
            turns.saveAndFlush(turn);
        } catch (DataIntegrityViolationException e) {
            // 唯一约束冲突无法区分是哪条索引；重查 RUNNING 拿到 turnId 供前端重挂
            throw inProgress(session,
                    turns.findByQaSessionIdAndStatus(session.getId(), QaTurnEntity.STATUS_RUNNING)
                            .orElse(null));
        }
        return new BeginOutcome(session, turn, scopedToken, false);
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

    /** 409 详情带进行中 turnId：前端可直接重挂该轮次的 SSE 流（P3）。 */
    private static ApiException inProgress(QaSessionEntity session, QaTurnEntity active) {
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("qaSessionId", session.getId().toString());
        if (active != null) {
            details.put("turnId", active.getId().toString());
        }
        return ApiException.conflict("QA_TURN_IN_PROGRESS",
                "A QA turn is already running for this session", details);
    }

    /**
     * @param scopedToken 新建轮次的明文 scoped token（仅此一次出 Runtime，落库只有 hash）
     */
    public record BeginOutcome(QaSessionEntity session, QaTurnEntity turn,
                               String scopedToken, boolean replayed) {
    }
}
