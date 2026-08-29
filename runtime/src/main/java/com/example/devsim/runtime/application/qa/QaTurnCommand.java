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
 * P6 reaper 前的 interim 保护：下一次 begin 发现 RUNNING 超过
 * {@link #ORPHAN_THRESHOLD} 时先置 FAILED（QA_TURN_ORPHANED）再放行。
 */
@Service
@Profile("!cli")
public class QaTurnCommand {

    /** 孤儿 RUNNING 轮次认定阈值（P6 reaper 正式兜底前的 interim 保护）。 */
    static final Duration ORPHAN_THRESHOLD = Duration.ofMinutes(5);

    private final TaskInstanceRepository instances;
    private final StepInstanceRepository steps;
    private final QaTurnRepository turns;
    private final QaSessionService sessionService;

    public QaTurnCommand(TaskInstanceRepository instances, StepInstanceRepository steps,
                         QaTurnRepository turns, QaSessionService sessionService) {
        this.instances = instances;
        this.steps = steps;
        this.turns = turns;
        this.sessionService = sessionService;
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
            QaTurnEntity existing = replay.get();
            if (QaTurnEntity.STATUS_RUNNING.equals(existing.getStatus())) {
                throw inProgress(session);
            }
            return new BeginOutcome(session, existing, true);
        }

        turns.findByQaSessionIdAndStatus(session.getId(), QaTurnEntity.STATUS_RUNNING)
                .ifPresent(active -> {
                    if (active.getCreatedAt().isBefore(Instant.now().minus(ORPHAN_THRESHOLD))) {
                        active.fail("QA_TURN_ORPHANED");
                        turns.save(active);
                    } else {
                        throw inProgress(session);
                    }
                });

        QaTurnEntity turn = new QaTurnEntity(
                UUID.randomUUID(), session.getId(), commandId, stepKey, message, QaPolicy.VERSION);
        try {
            // saveAndFlush：让 uk_qa_turn_active / uk_qa_turn_command 冲突在本事务内暴露
            turns.saveAndFlush(turn);
        } catch (DataIntegrityViolationException e) {
            throw inProgress(session);
        }
        return new BeginOutcome(session, turn, false);
    }

    private TaskInstanceEntity loadOwned(UUID instanceId, String userId) {
        TaskInstanceEntity instance = instances.findById(instanceId)
                .orElseThrow(() -> ApiException.notFound("TASK_STATE_NOT_FOUND", "Instance not found: " + instanceId));
        if (userId != null && !instance.getUserId().equals(userId)) {
            throw ApiException.notFound("TASK_STATE_NOT_FOUND", "Instance not found: " + instanceId);
        }
        return instance;
    }

    private static ApiException inProgress(QaSessionEntity session) {
        return ApiException.conflict("QA_TURN_IN_PROGRESS",
                "A QA turn is already running for this session",
                Map.of("qaSessionId", session.getId().toString()));
    }

    public record BeginOutcome(QaSessionEntity session, QaTurnEntity turn, boolean replayed) {
    }
}
