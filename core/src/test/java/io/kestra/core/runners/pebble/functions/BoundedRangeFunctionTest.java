package io.kestra.core.runners.pebble.functions;

import java.time.Duration;
import java.util.Collections;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.runners.VariableRenderer;

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

@MicronautTest
class BoundedRangeFunctionTest {
    @Inject
    VariableRenderer variableRenderer;

    @Test
    void shouldRenderNormalRange() throws IllegalVariableEvaluationException {
        String result = variableRenderer.render("{{ range(1, 5) }}", Collections.emptyMap());
        assertThat(result).isEqualTo("[1,2,3,4,5]");
    }

    @Test
    void shouldThrowWhenRangeExceedsMaxSize() {
        assertThatThrownBy(
            () -> variableRenderer.render("{{ range(0, 2000000000) }}", Collections.emptyMap())
        ).isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("cannot produce more than");
    }

    @Test
    void shouldThrowWhenDescendingRangeExceedsMaxSize() {
        assertThatThrownBy(
            () -> variableRenderer.render("{{ range(2000000000, 0, -1) }}", Collections.emptyMap())
        ).isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("cannot produce more than");
    }

    @Test
    void shouldThrowWhenRangeUpperLimitIsLongMax() {
        assertThatThrownBy(
            () -> variableRenderer.render("{{ range(0, 9223372036854775807) }}", Collections.emptyMap())
        ).isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("cannot produce more than 1000000 elements, but this call would produce 9223372036854775808.");
    }

    @Test
    void shouldThrowWhenRangeLowerLimitIsLongMin() {
        assertThatThrownBy(
            () -> variableRenderer.render("{{ range(start, 0) }}", Map.of("start", Long.MIN_VALUE))
        ).isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("cannot produce more than 1000000 elements, but this call would produce 9223372036854775809.");
    }

    @Test
    void shouldThrowWhenRangeSpansFullLongDomain() {
        assertThatThrownBy(
            () -> variableRenderer.render("{{ range(start, end) }}", Map.of("start", Long.MIN_VALUE, "end", Long.MAX_VALUE))
        ).isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("cannot produce more than 1000000 elements, but this call would produce 18446744073709551616.");
    }

    @Test
    void shouldRenderRangeWhenEndIsLongMax() {
        String result = assertTimeoutPreemptively(
            Duration.ofSeconds(2),
            () -> variableRenderer.render("{{ range(9223372036854775800, 9223372036854775807, 5) }}", Collections.emptyMap())
        );
        assertThat(result).isEqualTo("[9223372036854775800,9223372036854775805]");
    }

    @Test
    void shouldRenderDescendingRangeWhenEndIsLongMin() {
        String result = assertTimeoutPreemptively(
            Duration.ofSeconds(2),
            () -> variableRenderer.render("{{ range(start, end, -1) }}", Map.of("start", Long.MIN_VALUE + 1, "end", Long.MIN_VALUE))
        );
        assertThat(result).isEqualTo("[-9223372036854775807,-9223372036854775808]");
    }

    @Test
    void shouldAllowRangeAtMaxSize() throws IllegalVariableEvaluationException {
        String result = variableRenderer.render("{{ range(1, 1000000) | length }}", Collections.emptyMap());
        assertThat(result).isEqualTo("1000000");
    }

    @Test
    void shouldThrowWhenRangeIsOneOverMaxSize() {
        assertThatThrownBy(
            () -> variableRenderer.render("{{ range(1, 1000001) }}", Collections.emptyMap())
        ).isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("cannot produce more than 1000000 elements, but this call would produce 1000001.");
    }
}
