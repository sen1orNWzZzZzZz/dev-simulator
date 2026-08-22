package com.example.devsim.runtime.domain;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class StepStateMachineTest {

    private static final Map<StepStatus, Set<StepStatus>> EXPECTED = Map.of(
            StepStatus.LOCKED, Set.of(StepStatus.AVAILABLE),
            StepStatus.AVAILABLE, Set.of(StepStatus.IN_PROGRESS, StepStatus.CHECKING),
            StepStatus.IN_PROGRESS, Set.of(StepStatus.CHECKING),
            StepStatus.CHECKING, Set.of(StepStatus.PASSED, StepStatus.IN_PROGRESS, StepStatus.BLOCKED),
            // PASSED→IN_PROGRESS：finalChecks 未过时把必做步骤退回，让学员可重跑（CR P1-1）
            StepStatus.PASSED, Set.of(StepStatus.IN_PROGRESS),
            StepStatus.BLOCKED, Set.of(StepStatus.AVAILABLE, StepStatus.IN_PROGRESS));

    @Test
    void exhaustiveTransitionTable() {
        for (StepStatus from : StepStatus.values()) {
            for (StepStatus to : StepStatus.values()) {
                assertThat(StepStateMachine.canTransition(from, to))
                        .as("%s -> %s", from, to)
                        .isEqualTo(EXPECTED.get(from).contains(to));
            }
        }
    }
}
