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
    void inListWithNullElement() throws IllegalVariableEvaluationException {
        Map<String, Object> vars = new HashMap<>();
        vars.put("state", "SUCCESS");
        vars.put("list", Arrays.asList(null, "SUCCESS"));
        assertThat(variableRenderer.render("{{ state isIn list }}", vars)).isEqualTo("true");
        vars.put("list", Arrays.asList(null, "FAILED"));
        assertThat(variableRenderer.render("{{ state isIn list }}", vars)).isEqualTo("false");
    }

    @Test
    void inMapWithNullValue() throws IllegalVariableEvaluationException {
        Map<String, Object> map = new HashMap<>();
        map.put("empty", null);
        map.put("key", "value");
        Map<String, Object> vars = new HashMap<>();
        vars.put("map", map);
        vars.put("value", "value");
        assertThat(variableRenderer.render("{{ value isIn map }}", vars)).isEqualTo("true");
        assertThat(variableRenderer.render("{{ 'missing' isIn map }}", vars)).isEqualTo("false");
    }

    @Test
    void inIterableWithNullElement() throws IllegalVariableEvaluationException {
        Iterable<Object> iterable = () -> Arrays.<Object>asList(null, "SUCCESS").iterator();
        Map<String, Object> vars = new HashMap<>();
        vars.put("state", "SUCCESS");
        vars.put("iterable", iterable);
        assertThat(variableRenderer.render("{{ state isIn iterable }}", vars)).isEqualTo("true");
        vars.put("state", "FAILED");
        assertThat(variableRenderer.render("{{ state isIn iterable }}", vars)).isEqualTo("false");
    }

}
