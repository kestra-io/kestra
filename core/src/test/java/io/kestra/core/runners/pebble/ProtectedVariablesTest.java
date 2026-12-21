package io.kestra.core.runners.pebble;

import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.runners.VariableRenderer;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@KestraTest
class ProtectedVariablesTest {
    private static final Map<String, Object> VARIABLES = Map.of("flow", Map.of("tenantId", "main", "namespace", "io.kestra.tests", "id", "flow"));

    @Inject
    private VariableRenderer variableRenderer;

    static Stream<Arguments> protectedVariableBindings() {
        return ProtectedVariables.NAMES.stream().flatMap(name -> Stream.of(
            Arguments.of(name, "{% for " + name + " in [1] %}{% endfor %}"),
            Arguments.of(name, "{% set " + name + " = 1 %}"),
            Arguments.of(name, "{% macro m(" + name + ") %}{% endmacro %}")
        ));
    }

    @ParameterizedTest
    @MethodSource("protectedVariableBindings")
    void shouldRejectTemplateWhenItRedefinesAProtectedVariable(String name, String template) {
        assertThatThrownBy(() -> variableRenderer.render(template, VARIABLES))
            .isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("The variable '%s' is provided by Kestra and cannot be redefined in an expression.".formatted(name));
    }

    @ParameterizedTest
    @ValueSource(strings = { "{% macro m() %}{{ flow.tenantId }}{% endmacro %}{{ m(flow={'tenantId':'other'}) }}" })
    void shouldRejectMacroCallWhenItPassesAProtectedVariableAsANamedArgument(String template) {
        assertThatThrownBy(() -> variableRenderer.render(template, VARIABLES))
            .isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("The variable 'flow' is provided by Kestra and cannot be redefined in an expression.");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{% for item in ['ok'] %}{{ item }}{% endfor %}",
        "{% set item = 'ok' %}{{ item }}",
        "{% macro m(item) %}{{ item }}{% endmacro %}{{ m('ok') }}"
    })
    void shouldRenderTemplateWhenItBindsAVariableThatIsNotProtected(String template) throws IllegalVariableEvaluationException {
        assertThat(variableRenderer.render(template, VARIABLES)).isEqualTo("ok");
    }
}
