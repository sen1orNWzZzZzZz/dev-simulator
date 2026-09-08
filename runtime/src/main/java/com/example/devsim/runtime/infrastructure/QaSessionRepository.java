package com.example.devsim.runtime.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface QaSessionRepository extends JpaRepository<QaSessionEntity, UUID> {

    /** 业务键查找（D2：同一用户同一实例同一策略版本复用同一会话）。 */
    Optional<QaSessionEntity> findByUserIdAndTaskInstanceIdAndAgentPolicyVersion(
            String userId, UUID taskInstanceId, String agentPolicyVersion);

    /**
     * 懒创建：并发首次提问时 uk_qa_session 冲突静默跳过，随后 select 读回。
     * 必须用原生 ON CONFLICT 而不是 save + catch DIVE——JPA 异常会把当前事务
     * 标为 rollback-only，毒化同一事务的后续操作（与 activity insertIgnore 同理）。
     */
    @Modifying
    @Query(value = """
            insert into qa_session
                (id, tenant_id, user_id, task_instance_id, task_release_id, task_release_digest,
                 harness_session_id, agent_policy_version, status, created_at, lock_version)
            values (:id, :tenantId, :userId, :taskInstanceId, :taskReleaseId, :taskReleaseDigest,
                    :harnessSessionId, :agentPolicyVersion, 'ACTIVE', now(), 0)
            on conflict (user_id, task_instance_id, agent_policy_version) do nothing
            """, nativeQuery = true)
    int insertIgnore(@Param("id") UUID id,
                     @Param("tenantId") UUID tenantId,
                     @Param("userId") String userId,
                     @Param("taskInstanceId") UUID taskInstanceId,
                     @Param("taskReleaseId") UUID taskReleaseId,
                     @Param("taskReleaseDigest") String taskReleaseDigest,
                     @Param("harnessSessionId") UUID harnessSessionId,
                     @Param("agentPolicyVersion") String agentPolicyVersion);
}
