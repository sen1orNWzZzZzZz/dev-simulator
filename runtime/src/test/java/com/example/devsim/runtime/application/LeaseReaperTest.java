package com.example.devsim.runtime.application;

import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.sandbox.application.SandboxCoordinator;
import com.example.devsim.shared.events.EventPublisher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 租约扫描器测试（docs §5.4）：预警只发一次且落库、过期实例
 * RUNNING → EXPIRED → TERMINATED 并回收沙箱。
 */
class LeaseReaperTest {

    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private TaskInstanceRepository instances;
    private SandboxCoordinator coordinator;
    private EventPublisher events;
    private LeaseReaper reaper;

    private UUID instanceId;
    private TaskInstanceEntity instance;

    @BeforeEach
    void setUp() {
        instances = mock(TaskInstanceRepository.class);
        coordinator = mock(SandboxCoordinator.class);
        events = mock(EventPublisher.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));

        reaper = new LeaseReaper(instances, coordinator, events, txManager, "5m", "10m");

        instanceId = UUID.randomUUID();
        instance = new TaskInstanceEntity(instanceId, TENANT, "student-1", UUID.randomUUID(), "RUNNING", null);
    }

    @Test
    void warnExpiringSendsEventAndPersistsFlag() {
        instance.extendLease(Instant.now().plus(Duration.ofMinutes(2))); // 落在 5m 预警窗口内
        when(instances.findByStatusAndLeaseWarningSentFalseAndExpiresAtBefore(eq("RUNNING"), any()))
                .thenReturn(List.of(instance));

        reaper.warnExpiring();

        assertThat(instance.isLeaseWarningSent()).isTrue();
        verify(instances).save(instance);
        verify(events).publish(eq("task_instance"), eq(instanceId), eq("lease-warning"), any());
    }

    @Test
    void warnExpiringSkipsAlreadyExpiredInstance() {
        instance.extendLease(Instant.now().minus(Duration.ofMinutes(1))); // 已过期，交给回收分支
        when(instances.findByStatusAndLeaseWarningSentFalseAndExpiresAtBefore(eq("RUNNING"), any()))
                .thenReturn(List.of(instance));

        reaper.warnExpiring();

        assertThat(instance.isLeaseWarningSent()).isFalse();
        verify(events, never()).publish(any(), any(), eq("lease-warning"), any());
    }

    @Test
    void reclaimExpiredTransitionsToTerminatedAndDestroysSandbox() {
        instance.extendLease(Instant.now().minus(Duration.ofMinutes(1)));
        when(instances.findByStatusInAndExpiresAtBefore(eq(List.of("RUNNING", "EXPIRED")), any()))
                .thenReturn(List.of(instance));
        // 第二个事务重载实体（生产上是 merge 后版本号过期的规避）
        when(instances.findById(instanceId)).thenReturn(java.util.Optional.of(instance));

        reaper.reclaimExpired();

        assertThat(instance.getStatus()).isEqualTo("TERMINATED");
        verify(coordinator).destroy(instanceId);
        verify(events).publish(eq("task_instance"), eq(instanceId), eq("sandbox-status"),
                eq(java.util.Map.of("status", "EXPIRED")));
        verify(events).publish(eq("task_instance"), eq(instanceId), eq("sandbox-status"),
                eq(java.util.Map.of("status", "TERMINATED")));
    }

    @Test
    void reclaimResumesFromExpiredStatusWithoutRepubishingExpiredEvent() {
        // 上一轮在 EXPIRED 之后失败留下的实例：直接销毁并收尾，不重复发 EXPIRED 事件
        instance.transitionTo("EXPIRED");
        instance.extendLease(Instant.now().minus(Duration.ofMinutes(1)));
        when(instances.findByStatusInAndExpiresAtBefore(eq(List.of("RUNNING", "EXPIRED")), any()))
                .thenReturn(List.of(instance));
        when(instances.findById(instanceId)).thenReturn(java.util.Optional.of(instance));

        reaper.reclaimExpired();

        assertThat(instance.getStatus()).isEqualTo("TERMINATED");
        verify(coordinator).destroy(instanceId);
        verify(events, never()).publish(any(), any(), any(),
                eq(java.util.Map.of("status", "EXPIRED")));
        verify(events).publish(eq("task_instance"), eq(instanceId), eq("sandbox-status"),
                eq(java.util.Map.of("status", "TERMINATED")));
    }

    @Test
    void reclaimStaleProvisioningBlocksAndDestroys() {
        // PROVISIONING 兜底（P1-2）：expiresAt 为 NULL 扫不到到期回收，超 provision-timeout
        // 一律置 BLOCKED 并幂等销毁沙箱，防止容器泄漏
        TaskInstanceEntity stuck = new TaskInstanceEntity(
                UUID.randomUUID(), TENANT, "student-1", UUID.randomUUID(), "PROVISIONING", null);
        org.springframework.test.util.ReflectionTestUtils.setField(
                stuck, "createdAt", Instant.now().minus(Duration.ofMinutes(20)));
        when(instances.findByStatusAndCreatedAtBefore(eq("PROVISIONING"), any()))
                .thenReturn(List.of(stuck));
        when(instances.findById(stuck.getId())).thenReturn(java.util.Optional.of(stuck));

        reaper.reclaimStaleProvisioning();

        assertThat(stuck.getStatus()).isEqualTo("BLOCKED");
        verify(coordinator).destroy(stuck.getId());
        verify(events).publish(eq("task_instance"), eq(stuck.getId()), eq("sandbox-status"),
                eq(java.util.Map.of("status", "BLOCKED", "reason", "provision timeout")));
    }

    @Test
    void reclaimStaleProvisioningSkipsFreshInstances() {
        // 10 分钟窗口内的 PROVISIONING 实例由仓储查询过滤，不会进入回收列表
        when(instances.findByStatusAndCreatedAtBefore(eq("PROVISIONING"), any()))
                .thenReturn(List.of());

        reaper.reclaimStaleProvisioning();

        verify(coordinator, never()).destroy(any());
    }
}
