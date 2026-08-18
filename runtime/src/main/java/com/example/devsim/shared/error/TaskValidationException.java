package com.example.devsim.shared.error;

import java.util.List;

/** Raised when a task package fails validation; carries the full issue list. */
public class TaskValidationException extends RuntimeException {

    private final List<ValidationIssue> issues;

    public TaskValidationException(List<ValidationIssue> issues) {
        super("Task validation failed with " + issues.size() + " issue(s)");
        this.issues = List.copyOf(issues);
    }

    public List<ValidationIssue> issues() {
        return issues;
    }
}
