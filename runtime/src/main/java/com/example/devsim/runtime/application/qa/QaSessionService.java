package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.infrastructure.QaSessionEntity;
import com.example.devsim.runtime.infrastructure.QaSessionRepository;
import com.example.devsim.runtime.infrastructure.QaTurnEntity;
import com.example.devsim.runtime.infrastructure.QaTurnRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 答疑会话读写（ADR-002 D2）。懒创建走原生 insertIgnore + select 读回：
 * 并发首次提问的 uk 冲突零异常路径（JPA 异常会毒化持久化上下文，不能
 * catch DIVE 后续用同一 session）。
 */
@Service
@Profile("!cli")
public class QaSessionService {

    private final QaSessionRepository sessions;
    private final QaTurnRepository turns;
    private final TaskReleaseRepository releases;

    public QaSessionService(QaSessionRepository sessions, QaTurnRepository turns,
                            TaskReleaseRepository releases) {
        this.sessions = sessions;
        this.turns = turns;
        this.releases = releases;
    }

    /** 首次提问时懒创建（幂等）；已存在则直接读回复用。 */
    @Transactional
    public QaSessionEntity getOrCreate(TaskInstanceEntity instance) {
        Optional<QaSessionEntity> existing = sessions
                .findByUserIdAndTaskInstanceIdAndAgentPolicyVersion(
                        instance.getUserId(), instance.getId(), QaPolicy.VERSION);
        if (existing.isPresent()) {
            return existing.get();
        }
        TaskReleaseEntity release = releases.findById(instance.getReleaseId()).orElseThrow();
        sessions.insertIgnore(UUID.randomUUID(), instance.getTenantId(), instance.getUserId(),
                instance.getId(), release.getId(), release.getDigest(), UUID.randomUUID(),
                QaPolicy.VERSION);
        return sessions.findByUserIdAndTaskInstanceIdAndAgentPolicyVersion(
                instance.getUserId(), instance.getId(), QaPolicy.VERSION).orElseThrow();
    }

    /** 读会话（未提问过返回 empty——前端据此渲染身份声明块）。 */
    public Optional<QaSessionEntity> sessionFor(TaskInstanceEntity instance) {
        return sessions.findByUserIdAndTaskInstanceIdAndAgentPolicyVersion(
                instance.getUserId(), instance.getId(), QaPolicy.VERSION);
    }

    public List<QaTurnEntity> listTurns(QaSessionEntity session) {
        return turns.findByQaSessionIdOrderByCreatedAtAsc(session.getId());
    }
}
