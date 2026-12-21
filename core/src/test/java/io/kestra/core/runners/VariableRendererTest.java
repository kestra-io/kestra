package io.kestra.core.runners;

import java.math.BigDecimal;
import java.io.IOException;
import io.kestra.core.secret.SecretException;
import io.kestra.core.secret.SecretNotFoundException;
import io.kestra.core.secret.SecretService;
import io.micronaut.test.annotation.MockBean;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;

import io.micronaut.context.ApplicationContext;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@MicronautTest
class VariableRendererTest {

    @Inject
    ApplicationContext applicationContext;

    @Inject
    VariableRenderer.VariableConfiguration variableConfiguration;

    @Inject
    VariableRenderer variableRenderer;

    @Test
    void shouldRenderUsingAlternativeRendering() throws IllegalVariableEvaluationException {
        TestVariableRenderer renderer = new TestVariableRenderer(applicationContext, variableConfiguration);
        String render = renderer.render("{{ dummy }}", Map.of());
        Assertions.assertEquals("result", render);
    }

    @Test
    void shouldRenderContactUntypedStringExpression() throws IllegalVariableEvaluationException {
        TestVariableRenderer renderer = new TestVariableRenderer(applicationContext, variableConfiguration);
        String render = renderer.render("{{ prefix }}.kestra.{{ suffix }}", Map.of("prefix", "io", "suffix", "unittest"));
        Assertions.assertEquals("io.kestra.unittest", render);
    }

    @Test
    void shouldRenderContactTypedStringExpression() throws IllegalVariableEvaluationException {
        TestVariableRenderer renderer = new TestVariableRenderer(applicationContext, variableConfiguration);
        Object render = renderer.renderTyped("{{ prefix }}.kestra.{{ suffix }}", Map.of("prefix", "io", "suffix", "unittest"));
        Assertions.assertEquals("io.kestra.unittest", render);
    }

    @Test
    void shouldRenderMixedTypeInString() throws IllegalVariableEvaluationException {
        TestVariableRenderer renderer = new TestVariableRenderer(applicationContext, variableConfiguration);
        Object render = renderer.renderTyped("{\"a\": {{[1,2,3 ]}} }", Map.of());
        Assertions.assertEquals(Map.of("a", List.of(1, 2, 3)), render);
    }

    @Test
    void shouldRenderContactTypedNumberExpression() throws IllegalVariableEvaluationException {
        TestVariableRenderer renderer = new TestVariableRenderer(applicationContext, variableConfiguration);
        Object render = renderer.renderTyped("{{ prefix }}{{ suffix }}", Map.of("prefix", 10, "suffix", 42L));
        Assertions.assertEquals("1042", render);
    }

    @Test
    void shouldRenderTypedValueExpression() throws IllegalVariableEvaluationException {
        TestVariableRenderer renderer = new TestVariableRenderer(applicationContext, variableConfiguration);
        for (Object o : List.of(
            42, // Integer
            3.14, // Double
            true, // Boolean
            'x', // Character
            "hello", // String
            List.of(1, 2, 3), // List
            Map.of("a", 1), // Map
            new Object(), // Arbitrary object
            new BigDecimal("123.45") // BigDecimal
        )) {
            Object render = renderer.renderTyped("{{ input }}", Map.of("input", o));
            Assertions.assertEquals(o, render);
        }
    }

    @Test
    void shouldFailFastWhenSecretFunctionFailsInsteadOfFallingBackToHandlebars() {
        // When
        HandlebarsFallbackRenderer renderer = new HandlebarsFallbackRenderer(applicationContext, variableConfiguration);

        IllegalVariableEvaluationException exception = Assertions.assertThrows(
            IllegalVariableEvaluationException.class,
            () -> renderer.render("{{ secret('hr-squad') }}", Map.of("flow", Map.of("namespace", "io.kestra.unittest")))
        );

        // Then: The real infrastructure failure (Vault 503) must be propagated in the cause chain...
        assertThat(exception).hasRootCauseInstanceOf(SecretException.class);
        assertThat(exception).rootCause().hasMessageContaining("503");
        // ...and the Handlebars fallback must NOT have been invoked to mask it.
        assertThat(renderer.handlebarsFallbackInvoked).isFalse();
    }

    @Test
    void shouldNotFallBackToHandlebarsWhenRenderLimitIsExceeded() {
        HandlebarsFallbackRenderer renderer = new HandlebarsFallbackRenderer(applicationContext, variableConfiguration);

        assertThatThrownBy(() -> renderer.render("{{ 0 | jq('range(0; 900000000)') | length }}", Map.of()))
            .isInstanceOf(IllegalVariableEvaluationException.class)
            .hasMessageContaining("The jq range function cannot produce more than 1000000 values");
        assertThat(renderer.handlebarsFallbackInvoked).isFalse();
    }

    @Test
    void shouldKeepKeyOrderWhenRenderingMap() throws IllegalVariableEvaluationException {
        final Map<String, Object> input = new LinkedHashMap<>();
        input.put("foo-1", "A");
        input.put("foo-2", "B");

        final Map<String, Object> input_value3 = new LinkedHashMap<>();
        input_value3.put("bar-1", "C");
        input_value3.put("bar-2", "D");
        input_value3.put("bar-3", "E");
        //
        input.put("foo-3", input_value3);

        final Map<String, Object> result = variableRenderer.render(input, Map.of());
        assertThat(result.keySet()).containsExactly("foo-1", "foo-2", "foo-3");

        final Map<String, Object> result_value3 = (Map<String, Object>) result.get("foo-3");
        assertThat(result_value3.keySet()).containsExactly("bar-1", "bar-2", "bar-3");
    }

    @Test
    void shouldRenderStringAsEmptyForNull() throws IllegalVariableEvaluationException {
        assertThat(variableRenderer.render("{{ null }}", Map.of())).isEmpty();
        assertThat(variableRenderer.render("{{ true ? null : 'work' }}", Map.of())).isEmpty();
    }

    @Test
    void shouldRenderStringAsString() throws IllegalVariableEvaluationException {
        assertThat(variableRenderer.render("{{ false ? null : 'work' }}", Map.of())).isEqualTo("work");
        assertThat(variableRenderer.render("{{ 42 }}", Map.of())).isEqualTo("42");
        assertThat(variableRenderer.render("{{ true }}", Map.of())).isEqualTo("true");
    }

    @Test
    void shouldRenderStringAsEmptyForNullRecursively() throws IllegalVariableEvaluationException {
        assertThat(variableRenderer.render("{{ null }}", Map.of(), true)).isEmpty();
        assertThat(variableRenderer.render("prefix {{ null }}", Map.of(), true)).isEqualTo("prefix ");
    }

    @Test
    void shouldRenderStringWithExplicitEmptyOutput() throws IllegalVariableEvaluationException {
        assertThat(variableRenderer.render("{{ '' }}", Map.of())).isEqualTo("");
        assertThat(variableRenderer.render("prefix {{ null }}", Map.of())).isEqualTo("prefix ");
    }

    @Test
    void shouldRenderMapWithNullValues() throws IllegalVariableEvaluationException {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("key1", "{{ null }}");
        input.put("key2", "{{ 'hello' }}");
        input.put("key3", "static");
        Map<String, Object> result = variableRenderer.render(input, Map.of());
        assertThat(result.get("key1")).isNull();
        assertThat(result.get("key2")).isEqualTo("hello");
        assertThat(result.get("key3")).isEqualTo("static");
        assertThat(result).containsKey("key1");
    }

    public static class TestVariableRenderer extends VariableRenderer {

        public TestVariableRenderer(ApplicationContext applicationContext,
            VariableConfiguration variableConfiguration) {
            super(applicationContext, variableConfiguration);
        }

        @Override
        protected String alternativeRender(Exception e, String inline, Map<String, Object> variables) throws IllegalVariableEvaluationException {
            return "result";
        }
    }

    /**
     * Simulates the EE templates renderer ({@code io.kestra.plugin.templates.runners.VariableRenderer}):
     * its {@code alternativeRender} re-renders with Handlebars, which chokes on native Pebble syntax
     * and throws the cryptic {@code found: '...', expected: 'id'} error.
     */
    public static class HandlebarsFallbackRenderer extends VariableRenderer {

        boolean handlebarsFallbackInvoked = false;

        public HandlebarsFallbackRenderer(ApplicationContext applicationContext,
                                          VariableConfiguration variableConfiguration) {
            super(applicationContext, variableConfiguration);
        }

        @Override
        protected String alternativeRender(Exception e, String inline, Map<String, Object> variables) throws IllegalVariableEvaluationException {
            this.handlebarsFallbackInvoked = true;
            throw new IllegalVariableEvaluationException(
                "inline@4a54038:1:10: found: ''hr-squad'', expected: 'id'\n" + inline
            );
        }
    }

    /**
     * Simulates a Vault-backed secret manager that is unreachable (HTTP 502/503) while under heavy load.
     */
    @MockBean(SecretService.class)
    public static class VaultUnreachableSecretService extends SecretService {
        @Override
        public String findSecret(String tenantId, String namespace, String key) throws SecretNotFoundException, IOException {
            throw new SecretException("Vault is unreachable: HTTP 503 Service Unavailable");
        }
    }
}