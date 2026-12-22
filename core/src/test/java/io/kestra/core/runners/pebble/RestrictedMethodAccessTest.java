package io.kestra.core.runners.pebble;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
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
}
