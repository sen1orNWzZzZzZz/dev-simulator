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
            TaskInstanceStatus.COMPLETED, Set.of(),
            TaskInstanceStatus.EXPIRED, Set.of(),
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
        for (TaskInstanceStatus terminal : new TaskInstanceStatus[]{TaskInstanceStatus.COMPLETED, TaskInstanceStatus.EXPIRED, TaskInstanceStatus.TERMINATED}) {
            assertThat(terminal.isTerminal()).isTrue();
            for (TaskInstanceStatus to : TaskInstanceStatus.values()) {
                assertThatThrownBy(() -> TaskInstanceStateMachine.assertTransition(terminal, to))
                        .isInstanceOf(TaskInstanceStateMachine.IllegalStateTransitionException.class);
            }
        }
    }
}
