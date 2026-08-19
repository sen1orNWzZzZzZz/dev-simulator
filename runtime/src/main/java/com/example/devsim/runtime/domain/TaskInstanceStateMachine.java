package com.example.devsim.runtime.domain;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

/**
 * Centralized TaskInstance transition table — the only place a status change is
 * judged legal. Illegal migrations are rejected (TASK_STATE_* errors upstream).
 */
public final class TaskInstanceStateMachine {

    private static final Map<TaskInstanceStatus, Set<TaskInstanceStatus>> ALLOWED = new EnumMap<>(TaskInstanceStatus.class);

    static {
        ALLOWED.put(TaskInstanceStatus.CREATED, Set.of(TaskInstanceStatus.PROVISIONING, TaskInstanceStatus.TERMINATED));
        ALLOWED.put(TaskInstanceStatus.PROVISIONING, Set.of(TaskInstanceStatus.RUNNING, TaskInstanceStatus.BLOCKED, TaskInstanceStatus.TERMINATED));
        ALLOWED.put(TaskInstanceStatus.RUNNING, Set.of(TaskInstanceStatus.COMPLETED, TaskInstanceStatus.EXPIRED, TaskInstanceStatus.BLOCKED, TaskInstanceStatus.TERMINATED));
        ALLOWED.put(TaskInstanceStatus.BLOCKED, Set.of(TaskInstanceStatus.RUNNING, TaskInstanceStatus.TERMINATED));
        // COMPLETED/EXPIRED 后沙箱资源仍需回收，TERMINATED 是资源释放后的真正终态（docs 前端亦允许随时终止）。
        ALLOWED.put(TaskInstanceStatus.COMPLETED, Set.of(TaskInstanceStatus.TERMINATED));
        ALLOWED.put(TaskInstanceStatus.EXPIRED, Set.of(TaskInstanceStatus.TERMINATED));
        ALLOWED.put(TaskInstanceStatus.TERMINATED, Set.of());
    }

    private TaskInstanceStateMachine() {
    }

    public static boolean canTransition(TaskInstanceStatus from, TaskInstanceStatus to) {
        return ALLOWED.getOrDefault(from, Set.of()).contains(to);
    }

    public static TaskInstanceStatus assertTransition(TaskInstanceStatus from, TaskInstanceStatus to) {
        if (!canTransition(from, to)) {
            throw new IllegalStateTransitionException(from.name(), to.name());
        }
        return to;
    }

    public static final class IllegalStateTransitionException extends RuntimeException {
        public IllegalStateTransitionException(String from, String to) {
            super("Illegal transition " + from + " -> " + to);
        }
    }
}
