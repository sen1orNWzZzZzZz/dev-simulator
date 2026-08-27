package com.example.devsim.runtime.domain;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

/**
 * CheckRun-level transitions (ADR-001 D4):
 * QUEUED -> RUNNING (worker picked up) or CANCELLED;
 * RUNNING -> PASSED / FAILED / ERROR / TIMEOUT / CANCELLED.
 * Terminal states have no outgoing edges; ERROR/TIMEOUT are platform problems,
 * never a student failure (ADR-001 D9).
 */
public final class CheckRunStateMachine {

    private static final Map<CheckRunStatus, Set<CheckRunStatus>> ALLOWED = new EnumMap<>(CheckRunStatus.class);

    static {
        ALLOWED.put(CheckRunStatus.QUEUED, Set.of(CheckRunStatus.RUNNING, CheckRunStatus.CANCELLED));
        ALLOWED.put(CheckRunStatus.RUNNING, Set.of(
                CheckRunStatus.PASSED, CheckRunStatus.FAILED,
                CheckRunStatus.ERROR, CheckRunStatus.TIMEOUT, CheckRunStatus.CANCELLED));
    }

    private CheckRunStateMachine() {
    }

    public static boolean canTransition(CheckRunStatus from, CheckRunStatus to) {
        return ALLOWED.getOrDefault(from, Set.of()).contains(to);
    }

    public static CheckRunStatus assertTransition(CheckRunStatus from, CheckRunStatus to) {
        if (!canTransition(from, to)) {
            throw new TaskInstanceStateMachine.IllegalStateTransitionException(from.name(), to.name());
        }
        return to;
    }
}
