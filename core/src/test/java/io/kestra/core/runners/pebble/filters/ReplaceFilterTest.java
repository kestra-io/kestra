package io.kestra.core.runners.pebble.filters;

import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.runners.VariableRenderer;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.utils.RegexTestUtils;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@KestraTest
class ReplaceFilterTest {
    @Inject
    VariableRenderer variableRenderer;

    @Test
    void string() throws IllegalVariableEvaluationException {
        String render = variableRenderer.render("{{ 'john doe is john doe' | replace({'john': 'jane'}) }}", Map.of());

        assertThat(render).isEqualTo("jane doe is jane doe");
    }

    @Test
    void regexp() throws IllegalVariableEvaluationException {
        String render = variableRenderer.render("{{ 'aa1bb2cc3dd4ee5' | replace({'(\\d)': '-$1-'}, regexp=true) }}", Map.of());

        assertThat(render).isEqualTo("aa-1-bb-2-cc-3-dd-4-ee-5-");
    }

    @Test
    void mapWithNullValue() throws Exception {
        Map<String, Object> payload = new HashMap<>();
        payload.put("name", "john");
        payload.put("nick", null);

        String render = variableRenderer.render(
            "{{ payload | replace({'john': 'jane'}) | toJson(includeNulls=true) }}",
            Map.of("payload", payload)
        );

        assertThat(JacksonMapper.toMap(render))
            .containsEntry("name", "jane")
            .containsEntry("nick", null);
    }

    @Test
    void shouldKeepNonStringValuesInMapAndList() throws Exception {
        Map<String, Object> payload = Map.of("name", "a-b", "count", 5, "ok", true, "items", java.util.List.of(1, 2));

        String render = variableRenderer.render(
            "{{ payload | replace({'-': '_'}) | toJson }}",
            Map.of("payload", payload)
        );

        assertThat(JacksonMapper.toMap(render))
            .containsEntry("name", "a_b")
            .containsEntry("count", 5)
            .containsEntry("ok", true)
            .containsEntry("items", java.util.List.of(1, 2));
    }

    @Test
    void listWithNullItem() throws IllegalVariableEvaluationException {
        String render = variableRenderer.render(
            "{{ items | replace({'john': 'jane'}) | toJson }}",
            Map.of("items", Arrays.asList("john", null, Arrays.asList("john doe", null)))
        );

        assertThat(render).isEqualTo("[\"jane\",null,[\"jane doe\",null]]");
    }

    @Test
    void regexpReDoSShouldTimeout() {
        try {
            RegexTestUtils.resetAndSetTimeout(Duration.ofMillis(200));
            String evilInput = "a".repeat(25) + "b";

            assertThatThrownBy(
                () -> variableRenderer.render(
                    "{{ '" + evilInput + "' | replace({'(.*a){25}': 'x'}, regexp=true) }}", Map.of()
                )
            )
                .isInstanceOf(IllegalVariableEvaluationException.class)
                .hasMessageContaining("timed out");
        } finally {
            RegexTestUtils.reset();
        }
    }
}
