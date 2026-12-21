package io.kestra.core.runners.pebble.expression;

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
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
    void shouldHandleNullValueWhenCheckingInList() throws IllegalVariableEvaluationException {
        Map<String, Object> vars = new HashMap<>();
        vars.put("list", Arrays.asList("SUCCESS", null));

        assertThat(variableRenderer.render("{{ 'SUCCESS' isIn list }}", vars)).isEqualTo("true");
        assertThat(variableRenderer.render("{{ 'FAILED' isIn list }}", vars)).isEqualTo("false");
    }

    @Test
    void shouldHandleNullValueWhenCheckingInMap() throws IllegalVariableEvaluationException {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("key", null);

        Map<String, Object> vars = new HashMap<>();
        vars.put("map", map);

        assertThat(variableRenderer.render("{{ 'key' isIn map }}", vars)).isEqualTo("true");
        assertThat(variableRenderer.render("{{ 'missing' isIn map }}", vars)).isEqualTo("false");
    }

    @Test
    void shouldHandleNullValueWhenCheckingInIterable() throws IllegalVariableEvaluationException {
        Iterable<Object> iterable = () -> Arrays.<Object>asList(null, "SUCCESS").iterator();
        Map<String, Object> vars = new HashMap<>();
        vars.put("state", "SUCCESS");
        vars.put("iterable", iterable);
        assertThat(variableRenderer.render("{{ state isIn iterable }}", vars)).isEqualTo("true");
        vars.put("state", "FAILED");
        assertThat(variableRenderer.render("{{ state isIn iterable }}", vars)).isEqualTo("false");
    }
}
