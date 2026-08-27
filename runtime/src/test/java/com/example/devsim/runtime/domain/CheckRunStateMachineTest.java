package com.example.devsim.runtime.domain;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CheckRunStateMachineTest {

    private static final Map<CheckRunStatus, Set<CheckRunStatus>> EXPECTED = Map.of(
            CheckRunStatus.QUEUED, Set.of(CheckRunStatus.RUNNING, CheckRunStatus.CANCELLED),
            CheckRunStatus.RUNNING, Set.of(CheckRunStatus.PASSED, CheckRunStatus.FAILED,
                    CheckRunStatus.ERROR, CheckRunStatus.TIMEOUT, CheckRunStatus.CANCELLED),
            CheckRunStatus.PASSED, Set.of(),
            CheckRunStatus.FAILED, Set.of(),
            CheckRunStatus.ERROR, Set.of(),
            CheckRunStatus.TIMEOUT, Set.of(),
            CheckRunStatus.CANCELLED, Set.of());

    @Test
    void exhaustiveTransitionTable() {
        for (CheckRunStatus from : CheckRunStatus.values()) {
            for (CheckRunStatus to : CheckRunStatus.values()) {
                assertThat(CheckRunStateMachine.canTransition(from, to))
                        .as("%s -> %s", from, to)
                        .isEqualTo(EXPECTED.get(from).contains(to));
            }
        }
    }

    @Test
    void terminalStatesRejectFurtherTransitions() {
        assertThatThrownBy(() -> CheckRunStateMachine.assertTransition(
                CheckRunStatus.PASSED, CheckRunStatus.RUNNING))
                .isInstanceOf(TaskInstanceStateMachine.IllegalStateTransitionException.class);
    }
}
