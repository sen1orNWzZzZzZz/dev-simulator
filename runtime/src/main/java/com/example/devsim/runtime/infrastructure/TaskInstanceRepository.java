package com.example.devsim.runtime.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TaskInstanceRepository extends JpaRepository<TaskInstanceEntity, UUID> {

    /** ADR-003：幂等键租户内唯一（uk_task_instance_idem: tenant_id+user_id+idempotency_key）。 */
    Optional<TaskInstanceEntity> findByTenantIdAndUserIdAndIdempotencyKey(
            UUID tenantId, String userId, String idempotencyKey);

    List<TaskInstanceEntity> findByUserIdAndStatusIn(String userId, List<String> statuses);

    /** ADR-002 P1：shell 活动采集器轮询的运行中实例。 */
    List<TaskInstanceEntity> findByStatus(String status);

    /** 重连语义：用户在指定 release 上最新的活跃实例（存在即复用，不新建沙箱）。 */
    Optional<TaskInstanceEntity> findFirstByTenantIdAndUserIdAndReleaseIdAndStatusInOrderByCreatedAtDesc(
            UUID tenantId, String userId, UUID releaseId, List<String> statuses);

    /** BE-001：正式作业的恢复语义按 Attempt 边界（assignment）查找专属活跃实例，
     *  绝不复用自由练习（assignment_id 为 null）或其他作业的实例。 */
    Optional<TaskInstanceEntity> findFirstByTenantIdAndUserIdAndAssignmentIdAndStatusInOrderByCreatedAtDesc(
            UUID tenantId, String userId, UUID assignmentId, List<String> statuses);

    /** 每用户活跃实例计数（P1：并发上限；ADR-003 起按租户计）。 */
    long countByTenantIdAndUserIdAndStatusIn(UUID tenantId, String userId, List<String> statuses);

    /** BE-001 评审整改：Attempt 次数 = 本提交累计创建过的实例数（含已回收，幂等重放/恢复不新建故不计）。 */
    long countByTenantIdAndSubmissionId(UUID tenantId, UUID submissionId);

    /** PROVISIONING 兜底：创建时间早于阈值的卡死实例。 */
    List<TaskInstanceEntity> findByStatusAndCreatedAtBefore(String status, Instant threshold);

    /** 实例观察：当前租户全量列表（平台管理员跨租户用 findAllByOrderByCreatedAtDesc）。 */
    List<TaskInstanceEntity> findByTenantIdOrderByCreatedAtDesc(UUID tenantId);

    /** M2 实例观察：管理端全量列表（M2 不分页，TODO：量大后分页）。 */
    List<TaskInstanceEntity> findAllByOrderByCreatedAtDesc();

    /** M2 租约调度：预警窗口内且尚未预警的运行中实例。 */
    List<TaskInstanceEntity> findByStatusAndLeaseWarningSentFalseAndExpiresAtBefore(String status, Instant threshold);

    /** M2 租约调度：已到期的运行中实例。 */
    List<TaskInstanceEntity> findByStatusAndExpiresAtBefore(String status, Instant now);

    /**
     * M2 租约调度：已到期但尚未回收完毕的实例。含 EXPIRED 是为了自愈——上一轮回收
     * 在 EXPIRED 之后失败（如宿主机休眠/Docker 抖动）时，下一轮仍能兜底销毁并收尾。
     */
    List<TaskInstanceEntity> findByStatusInAndExpiresAtBefore(List<String> statuses, Instant now);
}
