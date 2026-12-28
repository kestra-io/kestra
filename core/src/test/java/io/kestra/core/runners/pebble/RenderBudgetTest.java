package io.kestra.core.runners.pebble;

import java.util.Collections;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.runners.DisplayExpressionRenderer;
import io.kestra.core.runners.VariableRenderer;

import io.micronaut.context.annotation.Property;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@MicronautTest
@Property(name = "kestra.variables.max-computed-size", value = "1000000")
class RenderBudgetTest {
    private static final String DOUBLING = "{% set s = 'a' %}{% for i in range(1, 40) %}{% set s = s ~ s %}{% endfor %}{{ s | length }}";

    @Inject
    VariableRenderer variableRenderer;

    @Inject
    DisplayExpressionRenderer displayExpressionRenderer;

    @Test
    void shouldStopStringDoublingWhenBudgetIsExceeded() {
        assertThatThrownBy(
            () -> variableRenderer.render(
                DOUBLING,
                Map.of()
            )
        ).isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("cannot compute values larger than 1000000");
    }

    @Test
    void shouldStopMacroDoublingWhenBudgetIsExceeded() {
        assertThatThrownBy(
            () -> variableRenderer.render(
                "{% macro d(n) %}{% if n > 0 %}{{ d(n - 1) }}{{ d(n - 1) }}{% else %}aaaaaaaaaa{% endif %}{% endmacro %}{{ d(40) | length }}",
                Map.of()
            )
        ).isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("cannot compute values larger than 1000000");
    }

    @Test
    void shouldFailWhenFromJsonParsesMoreThanTheBudget() {
        String json = "[" + String.join(",", Collections.nCopies(300_000, "[\"a\",\"a\"]")) + "]";

        assertThatThrownBy(() -> variableRenderer.render("{{ fromJson(json) | length }}", Map.of("json", json)))
            .isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("cannot compute values larger than 1000000");
    }

    @Test
    void shouldFailWhenJqBuildsMoreThanTheBudget() {
        assertThatThrownBy(() -> variableRenderer.render("{{ 0 | jq('[range(0; 400000) | {a: \"x\"}]') | length }}", Map.of()))
            .isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("cannot compute values larger than 1000000");
    }

    @Test
    void shouldParseNestedJsonWithinTheBudget() throws IllegalVariableEvaluationException {
        String json = "[" + String.join(",", Collections.nCopies(100_000, "[\"a\",\"a\"]")) + "]";

        assertThat(variableRenderer.render("{{ fromJson(json) | length }}", Map.of("json", json))).isEqualTo("100000");
    }

    @Test
    void shouldChargeMacroOutputOnceWhenSetToAVariable() throws IllegalVariableEvaluationException {
        String template = "{% macro m(s) %}{{ s }}{% endmacro %}{% set s = 'a' %}{% for i in range(1, 18) %}{% set s = s ~ s %}{% endfor %}"
            + "{% set t = m(s) %}{{ t | length }}";

        assertThat(variableRenderer.render(template, Map.of())).isEqualTo("262144");
    }

    @Test
    void shouldGiveEachRenderItsOwnBudget() throws IllegalVariableEvaluationException {
        String template = "{% set s = 'a' %}{% for i in range(1, 17) %}{% set s = s ~ s %}{% endfor %}{{ s | length }}";

        assertThat(variableRenderer.render(template, Map.of())).isEqualTo("131072");
        assertThat(variableRenderer.render(template, Map.of())).isEqualTo("131072");
    }

    @Test
    void shouldStopInterpolationDoublingInSetWhenBudgetIsExceeded() {
        assertThatThrownBy(
            () -> variableRenderer.render(
                "{% set s = 'a' %}{% for i in range(1, 40) %}{% set s = \"#{s}#{s}\" %}{% endfor %}{{ s | length }}",
                Map.of()
            )
        ).isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("cannot compute values larger than 1000000");
    }

    @Test
    void shouldStopInterpolationDoublingInMacroArgumentsWhenBudgetIsExceeded() {
        assertThatThrownBy(
            () -> variableRenderer.render(
                "{% macro d(s, n) %}{% if n > 0 %}{{ d(\"#{s}#{s}\", n - 1) }}{% else %}{{ s | length }}{% endif %}{% endmacro %}{{ d('a', 40) }}",
                Map.of()
            )
        ).isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("cannot compute values larger than 1000000");
    }

    @Test
    void shouldStopOutputGrowingInsideMacroBodyWhenBudgetIsExceeded() {
        assertThatThrownBy(
            () -> variableRenderer.render(
                "{% macro m() %}{% for i in range(1, 1000000) %}{% for j in range(1, 1000000) %}aaaaaaaaaa{% endfor %}{% endfor %}{% endmacro %}{{ m() | length }}",
                Map.of()
            )
        ).isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("cannot compute values larger than 1000000");
    }

    @Test
    void shouldKeepDefaultFilterWorkingOnMissingVariable() throws IllegalVariableEvaluationException {
        assertThat(variableRenderer.render("{{ missing | default('fallback') }}", Map.of())).isEqualTo("fallback");
    }

    @Test
    void shouldShareBudgetWithNestedRender() {
        String half = "{% set s = 'a' %}{% for i in range(1, 18) %}{% set s = s ~ s %}{% endfor %}{{ s | length }}";

        assertThatThrownBy(
            () -> variableRenderer.render(half + "{{ render(inner) }}", Map.of("inner", half))
        ).isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("cannot compute values larger than 1000000");
    }

    @Test
    void shouldKeepDisplayExpressionRawWhenBudgetIsExceeded() {
        String doubling = "{% set s = 'a' %}{% for i in [" + "1,".repeat(39) + "1] %}{% set s = s ~ s %}{% endfor %}{{ s | length }}";

        assertThat(displayExpressionRenderer.render(doubling, Map.of())).isEqualTo(doubling);
    }
}
