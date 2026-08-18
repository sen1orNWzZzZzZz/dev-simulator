package com.example.devsim.checker.domain;

import com.example.devsim.task.domain.AssertionSpec;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Evaluates the restricted assertion AST against a normalized actual value.
 * Returns PASSED/FAILED — never ERROR: a malformed assertion is rejected at
 * validation time, not at evaluation time.
 */
@Component
public class AssertionEngine {

    /** Max regex input length, guarding against catastrophic backtracking. */
    private static final int MAX_MATCHES_INPUT = 16 * 1024;

    public Outcome evaluate(AssertionSpec spec, Object actual) {
        if (spec == null) {
            return Outcome.pass("no assertion; checker status is authoritative");
        }
        List<String> ops = spec.activeOperators();
        if (ops.size() != 1) {
            throw new IllegalArgumentException("Assertion must set exactly one operator, found " + ops);
        }
        return switch (ops.get(0)) {
            case "equals" -> equals(spec.equals(), actual);
            case "contains" -> contains(spec.contains(), actual);
            case "matches" -> matches(spec.matches(), actual);
            case "greaterThan" -> greaterThan(spec.greaterThan(), actual);
            case "between" -> between(spec.between(), actual);
            case "jsonPath" -> jsonPath(spec.jsonPath(), actual);
            case "rows" -> rows(spec.rows(), actual);
            default -> throw new IllegalArgumentException("Unsupported operator: " + ops.get(0));
        };
    }

    private Outcome equals(Object expected, Object actual) {
        boolean ok = Objects.equals(normalize(expected), normalize(actual));
        return ok ? Outcome.pass("equals " + render(expected))
                  : Outcome.fail("expected " + render(expected) + " but was " + render(actual));
    }

    private Outcome contains(Object expected, Object actual) {
        boolean ok;
        if (actual instanceof List<?> list) {
            ok = list.stream().anyMatch(e -> Objects.equals(normalize(e), normalize(expected)));
        } else {
            ok = String.valueOf(actual).contains(String.valueOf(expected));
        }
        return ok ? Outcome.pass("contains " + render(expected))
                  : Outcome.fail(render(actual) + " does not contain " + render(expected));
    }

    private Outcome matches(String regex, Object actual) {
        String value = String.valueOf(actual);
        if (value.length() > MAX_MATCHES_INPUT) {
            value = value.substring(0, MAX_MATCHES_INPUT);
        }
        final Pattern pattern;
        try {
            pattern = Pattern.compile(regex);
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("Invalid assertion regex: " + regex, e);
        }
        boolean ok = pattern.matcher(value).find();
        return ok ? Outcome.pass("matches /" + regex + "/")
                  : Outcome.fail("value does not match /" + regex + "/");
    }

    private Outcome greaterThan(Number threshold, Object actual) {
        Double value = asNumber(actual);
        if (value == null) {
            return Outcome.fail("actual value " + render(actual) + " is not numeric");
        }
        boolean ok = value > threshold.doubleValue();
        return ok ? Outcome.pass(value + " > " + threshold)
                  : Outcome.fail(value + " is not > " + threshold);
    }

    private Outcome between(AssertionSpec.Between range, Object actual) {
        Double value = asNumber(actual);
        if (value == null) {
            return Outcome.fail("actual value " + render(actual) + " is not numeric");
        }
        boolean ok = value >= range.min().doubleValue() && value <= range.max().doubleValue();
        return ok ? Outcome.pass(value + " in [" + range.min() + ", " + range.max() + "]")
                  : Outcome.fail(value + " outside [" + range.min() + ", " + range.max() + "]");
    }

    private Outcome jsonPath(AssertionSpec.JsonPathAssertion jp, Object actual) {
        Object extracted = extractJsonPath(jp.path(), actual);
        if (extracted == JsonPathMiss.INSTANCE) {
            return Outcome.fail("path " + jp.path() + " not found in " + render(actual));
        }
        if (jp.equals() != null) {
            return equals(jp.equals(), extracted);
        }
        if (jp.contains() != null) {
            return contains(jp.contains(), extracted);
        }
        return Outcome.pass("path " + jp.path() + " = " + render(extracted));
    }

    /**
     * Minimal safe JSON-path: {@code $.a.b[0].c} over already-parsed Maps/Lists.
     * No filters, no wildcards, no script expressions.
     */
    static Object extractJsonPath(String path, Object root) {
        if (path == null || !path.startsWith("$")) {
            throw new IllegalArgumentException("jsonPath must start with '$': " + path);
        }
        Object current = root;
        for (String token : path.substring(1).split("\\.")) {
            if (token.isEmpty()) continue;
            String name = token;
            int index = -1;
            int bracket = token.indexOf('[');
            if (bracket >= 0) {
                name = token.substring(0, bracket);
                String idx = token.substring(bracket + 1, token.indexOf(']'));
                index = Integer.parseInt(idx.replace("'", ""));
            }
            if (!name.isEmpty()) {
                if (current instanceof Map<?, ?> map && map.containsKey(name)) {
                    current = map.get(name);
                } else {
                    return JsonPathMiss.INSTANCE;
                }
            }
            if (index >= 0) {
                if (current instanceof List<?> list && index < list.size()) {
                    current = list.get(index);
                } else {
                    return JsonPathMiss.INSTANCE;
                }
            }
        }
        return current;
    }

    private Outcome rows(AssertionSpec.RowCount rows, Object actual) {
        int count;
        if (actual instanceof List<?> list) {
            count = list.size();
        } else if (actual instanceof Number n) {
            count = n.intValue();
        } else {
            return Outcome.fail("rows assertion requires a list or a count, got " + render(actual));
        }
        boolean ok = (rows.min() == null || count >= rows.min()) && (rows.max() == null || count <= rows.max());
        return ok ? Outcome.pass(count + " row(s)")
                  : Outcome.fail(count + " row(s) outside expected range");
    }

    private static Double asNumber(Object value) {
        if (value instanceof Number n) return n.doubleValue();
        if (value instanceof String s) {
            try {
                return Double.parseDouble(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    /** YAML parses unquoted {@code yes}/{@code on} as booleans; compare them as strings. */
    private static Object normalize(Object v) {
        if (v instanceof Boolean b) return b ? "true" : "false";
        return v;
    }

    private static String render(Object v) {
        return v == null ? "<null>" : String.valueOf(v);
    }

    private enum JsonPathMiss { INSTANCE }

    public record Outcome(boolean passed, String message) {
        public static Outcome pass(String message) {
            return new Outcome(true, message);
        }

        public static Outcome fail(String message) {
            return new Outcome(false, message);
        }
    }
}
