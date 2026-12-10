package io.kestra.core.runners.pebble.expression;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.flows.State;
import io.kestra.core.runners.VariableRenderer;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

@KestraTest
public class InExpressionTest {
    @Inject
    VariableRenderer variableRenderer;

    @Test
    void inList() throws IllegalVariableEvaluationException {
        Map<String, Object> vars = new HashMap<>();
        vars.put("state", State.Type.SUCCESS);

        String render = variableRenderer.render("{{ state isIn ['SUCCESS', 'WARNING'] }}", vars);

        assertThat(render).isEqualTo("true");

        render = variableRenderer.render("{{ state isIn ['FAILED', 'KILLED'] }}", vars);

        assertThat(render).isEqualTo("false");
    }

    @Test
    void inMap() throws IllegalVariableEvaluationException {
        Map<String, Object> vars = new HashMap<>();
        vars.put("map", Map.of("key", "value"));
        vars.put("key", "key");
        vars.put("value", "value");

        String render = variableRenderer.render("{{ key isIn map }}", vars);

        assertThat(render).isEqualTo("true");

        render = variableRenderer.render("{{ value isIn map }}", vars);

        assertThat(render).isEqualTo("true");
    }

    @Test
    void inListWithNull() throws IllegalVariableEvaluationException {
        Map<String, Object> vars = new HashMap<>();
        vars.put("names", Arrays.asList("b", null));

        assertThat(variableRenderer.render("{{ 'a' isIn names }}", vars)).isEqualTo("false");
        assertThat(variableRenderer.render("{{ 'b' isIn names }}", vars)).isEqualTo("true");
    }

    @Test
    void inMapWithNull() throws IllegalVariableEvaluationException {
        Map<String, Object> mapWithNull = new HashMap<>();
        mapWithNull.put("key", null);
        mapWithNull.put(null, "value");

        Map<String, Object> vars = new HashMap<>();
        vars.put("map", mapWithNull);

        assertThat(variableRenderer.render("{{ 'key' isIn map }}", vars)).isEqualTo("true");
        assertThat(variableRenderer.render("{{ 'value' isIn map }}", vars)).isEqualTo("true");
        assertThat(variableRenderer.render("{{ 'missing' isIn map }}", vars)).isEqualTo("false");
    }

}
