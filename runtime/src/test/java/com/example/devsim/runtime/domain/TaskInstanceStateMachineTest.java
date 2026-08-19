package com.example.devsim.runtime.domain;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TaskInstanceStateMachineTest {

    private static final Map<TaskInstanceStatus, Set<TaskInstanceStatus>> EXPECTED = Map.of(
            TaskInstanceStatus.CREATED, Set.of(TaskInstanceStatus.PROVISIONING, TaskInstanceStatus.TERMINATED),
            TaskInstanceStatus.PROVISIONING, Set.of(TaskInstanceStatus.RUNNING, TaskInstanceStatus.BLOCKED, TaskInstanceStatus.TERMINATED),
            TaskInstanceStatus.RUNNING, Set.of(TaskInstanceStatus.COMPLETED, TaskInstanceStatus.EXPIRED, TaskInstanceStatus.BLOCKED, TaskInstanceStatus.TERMINATED),
            TaskInstanceStatus.BLOCKED, Set.of(TaskInstanceStatus.RUNNING, TaskInstanceStatus.TERMINATED),
            // 完成/到期后必须允许 TERMINATED 以回收沙箱资源
            TaskInstanceStatus.COMPLETED, Set.of(TaskInstanceStatus.TERMINATED),
            TaskInstanceStatus.EXPIRED, Set.of(TaskInstanceStatus.TERMINATED),
            TaskInstanceStatus.TERMINATED, Set.of());

    @Test
    void exhaustiveTransitionTable() {
        for (TaskInstanceStatus from : TaskInstanceStatus.values()) {
            for (TaskInstanceStatus to : TaskInstanceStatus.values()) {
                assertThat(TaskInstanceStateMachine.canTransition(from, to))
                        .as("%s -> %s", from, to)
                        .isEqualTo(EXPECTED.get(from).contains(to));
            }
        }
    }

    @Test
    void terminalStatesAreAbsorbing() {
        // COMPLETED/EXPIRED 只能走向 TERMINATED（资源回收），TERMINATED 完全吸收。
        for (TaskInstanceStatus terminal : new TaskInstanceStatus[]{TaskInstanceStatus.COMPLETED, TaskInstanceStatus.EXPIRED}) {
            assertThat(terminal.isTerminal()).isTrue();
            for (TaskInstanceStatus to : TaskInstanceStatus.values()) {
                if (to == TaskInstanceStatus.TERMINATED) {
                    assertThat(TaskInstanceStateMachine.assertTransition(terminal, to))
                            .isEqualTo(TaskInstanceStatus.TERMINATED);
                } else {
                    assertThatThrownBy(() -> TaskInstanceStateMachine.assertTransition(terminal, to))
                            .isInstanceOf(TaskInstanceStateMachine.IllegalStateTransitionException.class);
                }
            }
        }
        for (TaskInstanceStatus to : TaskInstanceStatus.values()) {
            assertThatThrownBy(() -> TaskInstanceStateMachine.assertTransition(TaskInstanceStatus.TERMINATED, to))
                    .isInstanceOf(TaskInstanceStateMachine.IllegalStateTransitionException.class);
        }
    }
}
