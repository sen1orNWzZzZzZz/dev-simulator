package com.example.devsim.task.application;

import com.example.devsim.shared.error.ValidationIssue;

import java.util.List;

/** Outcome of validating one task package across all layers. */
public record ValidationReport(List<ValidationIssue> issues) {

    public boolean isValid() {
        return issues.isEmpty();
    }

    public List<ValidationIssue> byLayer(String layer) {
        return issues.stream().filter(i -> i.layer().equals(layer)).toList();
    }

    public String render() {
        if (isValid()) {
            return "OK — no issues";
        }
        StringBuilder sb = new StringBuilder("FAILED — ").append(issues.size()).append(" issue(s)\n");
        issues.forEach(i -> sb.append("  ").append(i).append('\n'));
        return sb.toString();
    }
}
