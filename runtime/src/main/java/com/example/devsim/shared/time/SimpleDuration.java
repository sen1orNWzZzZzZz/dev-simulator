package com.example.devsim.shared.time;

import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses the simple duration shorthands used by Task YAML: {@code 300ms}, {@code 3s},
 * {@code 45m}, {@code 1h}, {@code 2d}.
 */
public final class SimpleDuration {

    private static final Pattern PATTERN = Pattern.compile("^(\\d+)(ms|s|m|h|d)$");

    private SimpleDuration() {
    }

    public static Duration parse(String value) {
        Matcher m = PATTERN.matcher(value == null ? "" : value.trim());
        if (!m.matches()) {
            throw new IllegalArgumentException("Invalid duration: '" + value + "' (expected e.g. 500ms, 3s, 45m, 1h)");
        }
        long amount = Long.parseLong(m.group(1));
        return switch (m.group(2)) {
            case "ms" -> Duration.ofMillis(amount);
            case "s" -> Duration.ofSeconds(amount);
            case "m" -> Duration.ofMinutes(amount);
            case "h" -> Duration.ofHours(amount);
            case "d" -> Duration.ofDays(amount);
            default -> throw new IllegalArgumentException("Unsupported unit in '" + value + "'");
        };
    }
}
