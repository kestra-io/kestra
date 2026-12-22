package io.kestra.core.runners;

import java.io.IOException;
import java.io.StringWriter;
import java.util.AbstractMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.kestra.core.runners.configuration.VariableConfiguration;
import io.kestra.core.runners.pebble.PebbleEngineFactory;
import io.kestra.core.runners.pebble.RenderBudget;
import io.kestra.core.utils.MapUtils;

import io.pebbletemplates.pebble.PebbleEngine;
import io.pebbletemplates.pebble.error.PebbleException;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * Renders Pebble expression strings for display purposes only — not for task execution.
 *
 * <p>
 * Resolution rules (see architecture decision in issue #16874):
 * <ul>
 * <li>{@code secret()} → {@code [secret: KEY]} (never invoked)</li>
 * <li>{@code env()} / {@code envs.*} → kept raw</li>
 * <li>Non-deterministic / IO / external functions ({@code now()}, {@code uuid()}, {@code kv()}, {@code read()}, …) → kept raw</li>
 * <li>{@code vars.*}, {@code flow.*}, {@code globals.*} → resolved</li>
 * <li>{@code inputs.*}, {@code outputs.*}, {@code execution.*} → resolved when an execution is present; raw otherwise</li>
 * </ul>
 *
 * <p>
 * Resolution is all-or-nothing: Pebble renders the whole template in a single pass, so a template
 * that contains any unresolvable expression (a function removed from the display engine, or a missing
 * variable under {@code strictVariables}) is kept entirely raw.
 */
@Singleton
@Slf4j
public class DisplayExpressionRenderer {

    private final PebbleEngine displayEngine;
    private final VariableConfiguration variableConfiguration;

    @Inject
    public DisplayExpressionRenderer(PebbleEngineFactory pebbleEngineFactory, VariableConfiguration variableConfiguration) {
        this.displayEngine = pebbleEngineFactory.createRestricted();
        this.variableConfiguration = variableConfiguration;
    }

    /**
     * Renders each expression for display and returns a map keyed by the raw expression,
     * so the caller can tell which rendered value belongs to which input.
     *
     * @param expressions the raw expressions to render (duplicates and nulls are ignored)
     * @param variables the variable context (flow-level, or execution-level)
     * @return a map {@code rawExpression -> resolvedValue}, insertion-ordered
     */
    public Map<String, String> render(List<String> expressions, Map<String, Object> variables) {
        var rendered = new LinkedHashMap<String, String>();
        if (expressions == null) {
            return rendered;
        }
        for (String expression : expressions) {
            if (expression != null) {
                rendered.put(expression, render(expression, variables));
            }
        }
        return rendered;
    }

    /**
     * Resolves a single template string for display.
     *
     * <p>
     * Rendering is all-or-nothing: if any expression in the template cannot be resolved, Pebble
     * aborts the render and the original template is returned unchanged.
     *
     * @param template the raw Pebble template (may be null or contain no expressions)
     * @param variables the variable context (flow-level, or execution-level)
     * @return the resolved display string, or the original template if it cannot be fully resolved
     */
    public String render(String template, Map<String, Object> variables) {
        if (template == null || !template.contains("{")) {
            return template;
        }

        try {
            var compiled = displayEngine.getLiteralTemplate(template);
            var writer = new StringWriter();
            RenderBudget.run(variableConfiguration, variables, () -> {
                compiled.evaluate(writer, withUnreadableEnvs(variables));
                return null;
            });
            return writer.toString();
        } catch (RuntimeException | IOException e) {
            // Whatever the failure, only this template is kept raw: the others of the batch must still render.
            return template;
        }
    }

    private static Map<String, Object> withUnreadableEnvs(Map<String, Object> variables) {
        Map<String, Object> displayable = new HashMap<>(MapUtils.emptyOnNull(variables));
        displayable.put(RunVariables.ENVS, new UnreadableMap());
        return displayable;
    }

    /** Fails the rendering when read: a missing variable would instead display the fallback of {@code envs.x ?? 'y'}. */
    private static final class UnreadableMap extends AbstractMap<String, Object> {
        @Override
        public Set<Entry<String, Object>> entrySet() {
            throw new PebbleException(null, "The environment variables are not available for display.");
        }
    }
}
