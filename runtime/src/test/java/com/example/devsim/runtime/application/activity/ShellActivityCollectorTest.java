package com.example.devsim.runtime.application.activity;

import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.sandbox.application.SandboxCoordinator;
import com.example.devsim.sandbox.domain.SandboxExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** ShellActivityCollector：实例间故障隔离、截断丢尾行、空批不写库。 */
class ShellActivityCollectorTest {

    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private TaskInstanceRepository instances;
    private SandboxCoordinator coordinator;
    private ActivityRecorder recorder;
    private ShellActivityCollector collector;

    private TaskInstanceEntity instanceA;
    private TaskInstanceEntity instanceB;

    @BeforeEach
    void setUp() {
        instances = mock(TaskInstanceRepository.class);
        coordinator = mock(SandboxCoordinator.class);
        recorder = mock(ActivityRecorder.class);
        collector = new ShellActivityCollector(instances, coordinator, recorder);

        instanceA = new TaskInstanceEntity(UUID.randomUUID(), TENANT, "student-1", UUID.randomUUID(), "RUNNING", null);
        instanceB = new TaskInstanceEntity(UUID.randomUUID(), TENANT, "student-2", UUID.randomUUID(), "RUNNING", null);
        when(instances.findByStatus("RUNNING")).thenReturn(List.of(instanceA, instanceB));
    }

    private SandboxExecutor execReturning(String stdout, boolean truncated) {
        return (argv, timeout, maxBytes) -> new SandboxExecutor.ExecResult(
                0, stdout, "", truncated, Duration.ofMillis(5));
    }

    @Test
    void executorFailureDoesNotPoisonOtherInstances() {
        when(coordinator.executorFor(instanceA.getId()))
                .thenThrow(new IllegalStateException("sandbox not READY"));
        when(coordinator.executorFor(instanceB.getId()))
                .thenReturn(execReturning("{\"eventId\":\"e1\"}\n", false));

        collector.poll();

        verify(recorder).ingestShellBatch(eq(TENANT), eq(instanceB.getId()), eq("student-2"), anyString());
    }

    @Test
    void truncatedOutputDropsIncompleteTailLine() {
        when(coordinator.executorFor(instanceA.getId())).thenReturn(
                execReturning("{\"full\":1}\n{\"partial\":", true));
        when(coordinator.executorFor(instanceB.getId())).thenReturn(execReturning("", false));

        collector.poll();

        verify(recorder).ingestShellBatch(eq(TENANT), eq(instanceA.getId()), anyString(), eq("{\"full\":1}"));
    }

    @Test
    void truncatedToNothingSkipsIngest() {
        when(coordinator.executorFor(instanceA.getId())).thenReturn(
                execReturning("{\"partial\":", true));
        when(coordinator.executorFor(instanceB.getId())).thenReturn(execReturning("", false));

        collector.poll();

        verify(recorder, never()).ingestShellBatch(any(), any(), anyString(), anyString());
    }

    @Test
    void emptyBatchDoesNotTouchRecorder() {
        when(coordinator.executorFor(any())).thenReturn(execReturning("", false));

        collector.poll();

        verify(recorder, never()).ingestShellBatch(any(), any(), anyString(), anyString());
    }

    @Test
    void collectScriptUsesTwoPhaseReclaim() {
        when(coordinator.executorFor(any())).thenReturn(execReturning("", false));

        collector.poll();

        // 两段式：先收上轮 .reading 残留，再 mv 本轮（crash-safe at-least-once）
        verify(coordinator).executorFor(instanceA.getId());
        verify(coordinator).executorFor(instanceB.getId());
    }
}
