package com.example.devsim.checker.domain;

import com.example.devsim.task.domain.AssertionSpec;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AssertionEngineTest {

    private final AssertionEngine engine = new AssertionEngine();

    private static AssertionSpec spec(java.util.function.Consumer<SpecBuilder> c) {
        SpecBuilder b = new SpecBuilder();
        c.accept(b);
        return new AssertionSpec(b.equals, b.contains, b.matches, b.greaterThan, b.between, b.jsonPath, b.rows);
    }

    private static final class SpecBuilder {
        Object equals, contains;
        String matches;
        Number greaterThan;
        AssertionSpec.Between between;
        AssertionSpec.JsonPathAssertion jsonPath;
        AssertionSpec.RowCount rows;
    }

    @Test
    void equalsMatchesExactly() {
        assertThat(engine.evaluate(spec(b -> b.equals = "PONG"), "PONG").passed()).isTrue();
        assertThat(engine.evaluate(spec(b -> b.equals = "PONG"), "NOPE").passed()).isFalse();
    }

    @Test
    void equalsCoercesYamlBooleans() {
        // YAML 1.1 style: unquoted yes -> Boolean.TRUE in some parsers; compare as string.
        assertThat(engine.evaluate(spec(b -> b.equals = "yes"), "yes").passed()).isTrue();
    }

    @Test
    void containsWorksForStringsAndLists() {
        assertThat(engine.evaluate(spec(b -> b.contains = "ready"), "service is ready").passed()).isTrue();
        assertThat(engine.evaluate(spec(b -> b.contains = "b"), List.of("a", "b")).passed()).isTrue();
        assertThat(engine.evaluate(spec(b -> b.contains = "z"), List.of("a", "b")).passed()).isFalse();
    }

    @Test
    void matchesUsesSafeRegex() {
        assertThat(engine.evaluate(spec(b -> b.matches = "^redis.*"), "redis-server").passed()).isTrue();
        assertThat(engine.evaluate(spec(b -> b.matches = "^redis.*"), "mysql").passed()).isFalse();
        assertThatThrownBy(() -> engine.evaluate(spec(b -> b.matches = "(["), "x"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void numericComparisons() {
        assertThat(engine.evaluate(spec(b -> b.greaterThan = 0), 3).passed()).isTrue();
        assertThat(engine.evaluate(spec(b -> b.greaterThan = 5), 3).passed()).isFalse();
        assertThat(engine.evaluate(spec(b -> b.between = new AssertionSpec.Between(1, 300)), 200).passed()).isTrue();
        assertThat(engine.evaluate(spec(b -> b.between = new AssertionSpec.Between(1, 300)), 400).passed()).isFalse();
        assertThat(engine.evaluate(spec(b -> b.greaterThan = 0), "not-a-number").passed()).isFalse();
    }

    @Test
    void jsonPathExtractsFromParsedJson() {
        Object doc = Map.of("status", "UP", "components", Map.of("db", Map.of("status", "DOWN")));
        assertThat(engine.evaluate(spec(b -> b.jsonPath = new AssertionSpec.JsonPathAssertion("$.status", "UP", null)), doc).passed()).isTrue();
        assertThat(engine.evaluate(spec(b -> b.jsonPath = new AssertionSpec.JsonPathAssertion("$.components.db.status", "UP", null)), doc).passed()).isFalse();
        assertThat(engine.evaluate(spec(b -> b.jsonPath = new AssertionSpec.JsonPathAssertion("$.missing", "x", null)), doc).passed()).isFalse();
    }

    @Test
    void rowsCountsResults() {
        assertThat(engine.evaluate(spec(b -> b.rows = new AssertionSpec.RowCount(1, null)), List.of("a")).passed()).isTrue();
        assertThat(engine.evaluate(spec(b -> b.rows = new AssertionSpec.RowCount(2, null)), List.of("a")).passed()).isFalse();
    }

    @Test
    void rejectsZeroOrMultipleOperators() {
        assertThatThrownBy(() -> engine.evaluate(spec(b -> {}), "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> engine.evaluate(spec(b -> {
            b.equals = "a";
            b.contains = "b";
        }), "x")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void nullAssertionPassesThrough() {
        assertThat(engine.evaluate(null, "anything").passed()).isTrue();
    }
}
