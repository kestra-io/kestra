package io.kestra.core.runners.pebble;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.runners.VariableRenderer;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@KestraTest
class RestrictedMethodAccessTest {
    private static final String DENIED = "For security reasons access to";

    @Inject
    private VariableRenderer variableRenderer;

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
}
