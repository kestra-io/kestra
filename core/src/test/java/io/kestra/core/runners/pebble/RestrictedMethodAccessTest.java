package io.kestra.core.runners.pebble;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.executions.Variables;
import io.kestra.core.runners.RunContextCache;
import io.kestra.core.runners.VariableRenderer;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@KestraTest
class RestrictedMethodAccessTest {
    private static final String DENIED = "For security reasons access to";

    @Inject
    private VariableRenderer variableRenderer;

    @Inject
    private RunContextCache runContextCache;

    @Test
    void shouldRejectOpeningAUriFromAnExpression(@TempDir Path tempDir) throws Exception {
        URI file = Files.writeString(tempDir.resolve("file.txt"), "content").toUri();

        assertThatThrownBy(() -> variableRenderer.render("{{ uri.toURL().openStream().readAllBytes() }}", Map.of("uri", file)))
            .isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining(DENIED);
    }

    @Test
    void shouldRejectMethodsOfIoTypes(@TempDir Path tempDir) throws Exception {
        Path file = Files.writeString(tempDir.resolve("file.txt"), "content");

        assertThatThrownBy(() -> variableRenderer.render("{{ value.openStream() }}", Map.of("value", file.toUri().toURL())))
            .isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining(DENIED);
        assertThatThrownBy(() -> variableRenderer.render("{{ value.delete() }}", Map.of("value", file.toFile())))
            .isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining(DENIED);
        assertThat(file).exists();
    }

    @Test
    void shouldRejectChangingTheDefaultLocale() {
        Locale initial = Locale.getDefault();
        try {
            assertThatThrownBy(() -> variableRenderer.render("{{ locale.setDefault(locale.forLanguageTag('tr')) }}", Map.of()))
                .isInstanceOf(IllegalVariableEvaluationException.class)
                .hasMessageContaining(DENIED);
            assertThat(Locale.getDefault()).isEqualTo(initial);
        } finally {
            Locale.setDefault(initial);
        }
    }

    @Test
    void shouldRejectMethodsOfThePebbleTemplate() {
        assertThatThrownBy(() -> variableRenderer.render("{{ template.importNamedMacrosFromTemplate('application.yml', []) }}", Map.of()))
            .isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining(DENIED);
    }

    @Test
    void shouldStillReadTheComponentsOfAUri() throws IllegalVariableEvaluationException {
        Map<String, Object> variables = Map.of("uri", URI.create("https://example.org/a/b"));

        assertThat(variableRenderer.render("{{ uri }} {{ uri.host }} {{ uri.getPath() }} {{ uri.resolve('/c') }}", variables))
            .isEqualTo("https://example.org/a/b example.org /a/b https://example.org/c");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{{ envs.put('added', 'value') }}",
        "{{ envs.clear() }}",
        "{{ globals.put('added', 'value') }}",
        "{{ globals.nested.put('added', 'value') }}",
        "{{ globals.nested.clear() }}",
        "{{ globals.list.add('added') }}"
    })
    void shouldRejectChangingTheSharedVariables(String expression) {
        Map<String, Object> variables = Map.of("envs", runContextCache.getEnvVars(), "globals", runContextCache.getGlobalVars());

        assertThatThrownBy(() -> variableRenderer.render(expression, variables))
            .isInstanceOf(IllegalVariableEvaluationException.class);

        assertThat(runContextCache.getEnvVars()).isNotEmpty().doesNotContainKey("added");
        assertThat(runContextCache.getGlobalVars().get("nested")).isEqualTo(Map.of("int", 2));
        assertThat(runContextCache.getGlobalVars().get("list")).isEqualTo(List.of("b", "c", "a"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = { "sort;a,b,c", "rsort;c,b,a", "reverse;a,c,b" })
    void shouldApplyInPlaceFiltersToTheSharedVariables(String filter, String expected) throws IllegalVariableEvaluationException {
        Map<String, Object> variables = Map.of("globals", runContextCache.getGlobalVars());

        assertThat(variableRenderer.render("{{ globals.list | " + filter + " | join(',') }}", variables)).isEqualTo(expected);
        assertThat(runContextCache.getGlobalVars().get("list")).isEqualTo(List.of("b", "c", "a"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{{ flow.put('namespace', 'other') }}",
        "{{ flow.remove('namespace') }}",
        "{{ flow.clear() }}",
        "{{ flow.getDelegate().put('namespace', 'other') }}",
        "{{ outputs.task.values.getDelegate().add('d') }}",
        "{{ flow.keySet().remove('namespace') }}",
        "{{ flow.values().clear() }}",
        "{% for entry in flow.entrySet() %}{{ entry.setValue('other') }}{% endfor %}",
        "{{ outputs.task.values.add('d') }}",
        "{{ outputs.task.values.subList(0, 1).clear() }}",
        "{% for output in outputs.values() %}{{ output.put('values', 'other') }}{% endfor %}",
        "{{ [flow][0].put('namespace', 'other') }}"
    })
    void shouldRejectChangingTheVariables(String expression) {
        Map<String, Object> variables = mutableVariables();

        assertThatThrownBy(() -> variableRenderer.render(expression, variables)).isInstanceOf(IllegalVariableEvaluationException.class);
        assertThat(variables).isEqualTo(mutableVariables());
    }

    @Test
    void shouldLeaveTheVariablesUnchangedWhenAnExpressionSetsOne() throws IllegalVariableEvaluationException {
        Map<String, Object> variables = mutableVariables();

        assertThat(variableRenderer.render("{% set vars = 'other' %}{{ vars }}", variables)).isEqualTo("other");
        assertThat(variables).isEqualTo(mutableVariables());
    }

    @Test
    void shouldReturnTheOriginalVariableWhenRenderingTyped() throws IllegalVariableEvaluationException {
        Map<String, Object> variables = mutableVariables();

        assertThat(variableRenderer.renderTyped("{{ outputs }}", variables)).isSameAs(variables.get("outputs"));
    }

    @Test
    void shouldKeepTheNullValuesOfTheOutputs() throws IllegalVariableEvaluationException {
        Map<String, Object> outputs = new HashMap<>();
        outputs.put("value", null);

        assertThat(variableRenderer.render("{{ outputs.task }}", Map.of("outputs", Map.of("task", Variables.inMemory(outputs)))))
            .isEqualTo("{\"value\":null}");
    }

    private static Map<String, Object> mutableVariables() {
        return new HashMap<>(
            Map.of(
                "flow", new HashMap<>(Map.of("namespace", "io.kestra.tests")),
                "vars", new HashMap<>(Map.of("key", "value")),
                "outputs", new HashMap<>(Map.of("task", new HashMap<>(Map.of("values", new ArrayList<>(List.of("b", "c", "a"))))))
            )
        );
    }
}
