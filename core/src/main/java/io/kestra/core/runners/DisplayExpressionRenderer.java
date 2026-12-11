package io.kestra.core.runners;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Renders Pebble expression strings for display purposes only, not for task execution.
 *
 * <p>
 * Expressions go through the {@link PreviewVariableRenderer}, so an expression calling a function it removes, like
 * {@code secret()}, {@code kv()} or {@code read()}, is kept raw.
 *
 * <p>
 * Resolution is all-or-nothing: Pebble renders the whole template in a single pass, so a template
 * that contains any unresolvable expression (a denied function, or a missing
 * variable under {@code strictVariables}) is kept entirely raw.
 */
@Singleton
public class DisplayExpressionRenderer {

    private final PreviewVariableRenderer previewVariableRenderer;

    @Inject
    public DisplayExpressionRenderer(PreviewVariableRenderer previewVariableRenderer) {
        this.previewVariableRenderer = previewVariableRenderer;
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
            Object rendered = previewVariableRenderer.renderOnce(template, variables, true);
            return rendered == null ? "" : (String) rendered;
        } catch (IllegalVariableEvaluationException e) {
            // Missing variable, bad syntax or a removed function: keep the template raw.
            return template;
        }
    }
}
