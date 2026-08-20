package com.example.devsim.task.domain;

import com.example.devsim.task.domain.TaskReleaseStateMachine.Status;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TaskReleaseStateMachineTest {

    private static final Map<Status, Set<Status>> EXPECTED = Map.of(
            Status.DRAFT, Set.of(Status.VALIDATING),
            Status.VALIDATING, Set.of(Status.TESTED, Status.REJECTED),
            Status.TESTED, Set.of(Status.PUBLISHED, Status.REJECTED),
            Status.REJECTED, Set.of(Status.DRAFT, Status.VALIDATING),
            Status.PUBLISHED, Set.of(Status.DEPRECATED),
            Status.DEPRECATED, Set.of(Status.ARCHIVED),
            Status.ARCHIVED, Set.of());

    @Test
    void exhaustiveTransitionTable() {
        for (Status from : Status.values()) {
            for (Status to : Status.values()) {
                assertThat(TaskReleaseStateMachine.canTransition(from, to))
                        .as("%s -> %s", from, to)
                        .isEqualTo(EXPECTED.get(from).contains(to));
            }
        }
    }

    @Test
    void publishedReleaseCannotGoBack() {
        assertThatThrownBy(() -> TaskReleaseStateMachine.assertTransition(Status.PUBLISHED, Status.DRAFT))
                .isInstanceOf(TaskReleaseStateMachine.IllegalTransitionException.class);
        assertThatThrownBy(() -> TaskReleaseStateMachine.assertTransition(Status.ARCHIVED, Status.DEPRECATED))
                .isInstanceOf(TaskReleaseStateMachine.IllegalTransitionException.class);
    }
}
