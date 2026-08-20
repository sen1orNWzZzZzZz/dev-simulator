package com.example.devsim.task.domain;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

/**
 * TaskRelease lifecycle (docs §9.1): the only place a release status change is judged
 * legal. Published releases are immutable — content changes require a new version.
 * TaskDefinition.status mirrors this workflow at the task level (driven by TaskReviewService).
 */
public final class TaskReleaseStateMachine {

    public enum Status { DRAFT, VALIDATING, TESTED, REJECTED, PUBLISHED, DEPRECATED, ARCHIVED }

    private static final Map<Status, Set<Status>> ALLOWED = new EnumMap<>(Status.class);

    static {
        ALLOWED.put(Status.DRAFT, Set.of(Status.VALIDATING));
        ALLOWED.put(Status.VALIDATING, Set.of(Status.TESTED, Status.REJECTED));
        ALLOWED.put(Status.TESTED, Set.of(Status.PUBLISHED, Status.REJECTED));
        // 驳回后作者可重新提交同一 digest 的候选（导入即复位 DRAFT）
        ALLOWED.put(Status.REJECTED, Set.of(Status.DRAFT, Status.VALIDATING));
        ALLOWED.put(Status.PUBLISHED, Set.of(Status.DEPRECATED));
        ALLOWED.put(Status.DEPRECATED, Set.of(Status.ARCHIVED));
        ALLOWED.put(Status.ARCHIVED, Set.of());
    }

    private TaskReleaseStateMachine() {
    }

    public static boolean canTransition(Status from, Status to) {
        return ALLOWED.getOrDefault(from, Set.of()).contains(to);
    }

    public static Status assertTransition(Status from, Status to) {
        if (!canTransition(from, to)) {
            throw new IllegalTransitionException(from.name(), to.name());
        }
        return to;
    }

    public static final class IllegalTransitionException extends RuntimeException {
        public IllegalTransitionException(String from, String to) {
            super("Illegal release transition " + from + " -> " + to);
        }
    }
}
