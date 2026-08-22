package com.example.devsim.runtime.domain;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

/**
 * Step-level transitions:
 * LOCKED -> AVAILABLE (deps passed) -> IN_PROGRESS (student engaged) -> CHECKING ->
 * PASSED (rule met) or back to IN_PROGRESS (FAILED) or BLOCKED (infra problem).
 * BLOCKED can recover to AVAILABLE/IN_PROGRESS; PASSED is terminal per instance.
 */
public final class StepStateMachine {

    private static final Map<StepStatus, Set<StepStatus>> ALLOWED = new EnumMap<>(StepStatus.class);

    static {
        ALLOWED.put(StepStatus.LOCKED, Set.of(StepStatus.AVAILABLE));
        ALLOWED.put(StepStatus.AVAILABLE, Set.of(StepStatus.IN_PROGRESS, StepStatus.CHECKING));
        ALLOWED.put(StepStatus.IN_PROGRESS, Set.of(StepStatus.CHECKING));
        ALLOWED.put(StepStatus.CHECKING, Set.of(StepStatus.PASSED, StepStatus.IN_PROGRESS, StepStatus.BLOCKED));
        // PASSED → IN_PROGRESS 仅用于 finalChecks 未过时的回退重试（CheckEngine.tryCompleteTask），
        // 否则实例会永远卡在"步骤全过但任务未完成"的死局。
        ALLOWED.put(StepStatus.PASSED, Set.of(StepStatus.IN_PROGRESS));
        ALLOWED.put(StepStatus.BLOCKED, Set.of(StepStatus.AVAILABLE, StepStatus.IN_PROGRESS));
    }

    private StepStateMachine() {
    }

    public static boolean canTransition(StepStatus from, StepStatus to) {
        return ALLOWED.getOrDefault(from, Set.of()).contains(to);
    }

    public static StepStatus assertTransition(StepStatus from, StepStatus to) {
        if (!canTransition(from, to)) {
            throw new TaskInstanceStateMachine.IllegalStateTransitionException(from.name(), to.name());
        }
        return to;
    }
}
