package com.example.devsim.learning.application;

import com.example.devsim.learning.infrastructure.SubmissionEntity;
import com.example.devsim.learning.infrastructure.SubmissionRepository;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * BE-001 评审整改：首次启动作业的并发安全 Submission 创建。
 * 两个并发 startAssignment 都未命中既有 Submission 时，uk(assignment_id, user_id)
 * 会拒绝后到者。若在同一事务内插入，约束冲突会中止整个外层事务（后续语句全部失败）；
 * 因此在独立的 REQUIRES_NEW 事务中插入——冲突只回滚内层事务，外层捕获后回读胜出行，
 * 把 500 转化为可靠复用。
 */
@Service
@Profile("!cli")
public class SubmissionCreator {

    private final SubmissionRepository submissions;

    public SubmissionCreator(SubmissionRepository submissions) {
        this.submissions = submissions;
    }

    /** 独立事务插入并立即 flush，让唯一键冲突在此处（而非外层事务提交时）暴露。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public SubmissionEntity createFresh(UUID tenantId, UUID assignmentId, UUID userId) {
        return submissions.saveAndFlush(
                new SubmissionEntity(UUID.randomUUID(), tenantId, assignmentId, userId));
    }
}
