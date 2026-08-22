package com.example.devsim.runtime.application;

import com.example.devsim.runtime.domain.TaskInstanceStateMachine;
import com.example.devsim.runtime.domain.TaskInstanceStatus;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.sandbox.application.SandboxCoordinator;
import com.example.devsim.shared.events.EventPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Lease sweep (docs §5.4): warns shortly before expiry (lease-warning event, once per
 * instance, persisted so restarts don't re-warn) and reclaims expired instances
 * (RUNNING → EXPIRED → TERMINATED + manifest-based sandbox destroy).
 * Each instance is processed in its own transaction so one failure can't poison the batch.
 * Multi-replica deployments need a leader lock (TODO: ShedLock).
 */
@Component
@Profile("!cli")
public class LeaseReaper {

    private static final Logger log = LoggerFactory.getLogger(LeaseReaper.class);

    private final TaskInstanceRepository instances;
    private final SandboxCoordinator sandboxCoordinator;
    private final EventPublisher events;
    private final TransactionTemplate tx;
    private final Duration warnBefore;
    private final Duration provisionTimeout;

    public LeaseReaper(TaskInstanceRepository instances, SandboxCoordinator sandboxCoordinator,
                       EventPublisher events,
                       org.springframework.transaction.PlatformTransactionManager txManager,
                       @Value("${devsim.lease.warn-before:5m}") String warnBefore,
                       @Value("${devsim.lease.provision-timeout:10m}") String provisionTimeout) {
        this.instances = instances;
        this.sandboxCoordinator = sandboxCoordinator;
        this.events = events;
        this.tx = new TransactionTemplate(txManager);
        this.warnBefore = Duration.parse("PT" + warnBefore);
        this.provisionTimeout = Duration.parse("PT" + provisionTimeout);
    }

    @Scheduled(fixedDelayString = "${devsim.lease.sweep-interval-ms:30000}")
    public void sweep() {
        warnExpiring();
        reclaimExpired();
        reclaimStaleProvisioning();
    }

    void warnExpiring() {
        Instant threshold = Instant.now().plus(warnBefore);
        List<TaskInstanceEntity> expiring = instances
                .findByStatusAndLeaseWarningSentFalseAndExpiresAtBefore(TaskInstanceStatus.RUNNING.name(), threshold);
        for (TaskInstanceEntity instance : expiring) {
            if (instance.getExpiresAt() == null || instance.getExpiresAt().isBefore(Instant.now())) {
                continue; // 已过期，交给 reclaim 分支
            }
            try {
                tx.executeWithoutResult(s -> {
                    instance.setLeaseWarningSent(true);
                    instances.save(instance);
                    events.publish("task_instance", instance.getId(), "lease-warning", Map.of(
                            "expiresAt", instance.getExpiresAt().toString(),
                            "remainingSeconds", Duration.between(Instant.now(), instance.getExpiresAt()).toSeconds()));
                });
                log.info("Lease warning sent for instance {} (expires {})", instance.getId(), instance.getExpiresAt());
            } catch (Exception e) {
                log.warn("Lease warning failed for {}: {}", instance.getId(), e.getMessage());
            }
        }
    }

    void reclaimExpired() {
        List<TaskInstanceEntity> expired = instances.findByStatusInAndExpiresAtBefore(
                List.of(TaskInstanceStatus.RUNNING.name(), TaskInstanceStatus.EXPIRED.name()), Instant.now());
        for (TaskInstanceEntity instance : expired) {
            UUID id = instance.getId();
            try {
                if (TaskInstanceStatus.RUNNING.name().equals(instance.getStatus())) {
                    tx.executeWithoutResult(s -> {
                        transition(instance, TaskInstanceStatus.EXPIRED);
                        events.publish("task_instance", id, "sandbox-status", Map.of("status", "EXPIRED"));
                    });
                }
                // Docker 副作用在事务外；destroy 幂等（沙箱已销毁时仅落库状态）
                sandboxCoordinator.destroy(id);
                tx.executeWithoutResult(s -> {
                    // 上一个事务的 merge 不会让本对象拿到新版本号，重载后再迁移，避免乐观锁冲突
                    TaskInstanceEntity fresh = instances.findById(id).orElseThrow();
                    transition(fresh, TaskInstanceStatus.TERMINATED);
                    events.publish("task_instance", id, "sandbox-status", Map.of("status", "TERMINATED"));
                });
                log.info("Instance {} lease expired; sandbox reclaimed", id);
            } catch (Exception e) {
                log.error("Lease reclaim failed for {}: {}", id, e.getMessage());
            }
        }
    }

    /**
     * PROVISIONING 兜底（P1）：事务提交后、异步 provision 执行前进程重启，或镜像拉取挂死，
     * 实例会永久停在 PROVISIONING（expiresAt 为 NULL，到期回收扫不到），容器随之泄漏。
     * 超过 provision-timeout 一律置 BLOCKED 并幂等销毁沙箱；用户可经 reset 重建。
     */
    void reclaimStaleProvisioning() {
        List<TaskInstanceEntity> stale = instances.findByStatusAndCreatedAtBefore(
                TaskInstanceStatus.PROVISIONING.name(), Instant.now().minus(provisionTimeout));
        for (TaskInstanceEntity instance : stale) {
            UUID id = instance.getId();
            try {
                tx.executeWithoutResult(s -> {
                    TaskInstanceEntity fresh = instances.findById(id).orElseThrow();
                    transition(fresh, TaskInstanceStatus.BLOCKED);
                    events.publish("task_instance", id, "sandbox-status",
                            Map.of("status", "BLOCKED", "reason", "provision timeout"));
                });
                sandboxCoordinator.destroy(id); // 幂等：沙箱可能从未建成
                log.warn("Instance {} stuck in PROVISIONING over {}; marked BLOCKED", id, provisionTimeout);
            } catch (Exception e) {
                log.error("Stale provisioning reclaim failed for {}: {}", id, e.getMessage());
            }
        }
    }

    private void transition(TaskInstanceEntity instance, TaskInstanceStatus to) {
        TaskInstanceStateMachine.assertTransition(
                TaskInstanceStatus.valueOf(instance.getStatus()), to);
        instance.transitionTo(to.name());
        instances.save(instance);
    }
}
