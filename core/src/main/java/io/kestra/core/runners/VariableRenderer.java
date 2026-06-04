package io.kestra.core.runners;

import java.io.IOException;
import java.util.*;
import java.util.function.BinaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.exceptions.OutputLoadingException;
import io.kestra.core.runners.configuration.VariableConfiguration;
import io.kestra.core.runners.pebble.*;
import io.kestra.core.serializers.JacksonMapper;

import io.micronaut.core.annotation.Nullable;
import io.pebbletemplates.pebble.PebbleEngine;
import io.pebbletemplates.pebble.error.AttributeNotFoundException;
import io.pebbletemplates.pebble.error.PebbleException;
import io.pebbletemplates.pebble.template.PebbleTemplate;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Singleton
public class VariableRenderer {
    private static final Pattern RAW_OPENING_TAG = Pattern.compile("\\{%-*\\s*raw\\s*-*%}");
    private static final Pattern RAW_CLOSING_TAG = Pattern.compile("\\{%-*\\s*endraw\\s*-*%}");
    private static final Pattern RAW_PLACEHOLDER = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    public static final int MAX_RENDERING_AMOUNT = 100;
    public static final String RENDER_DEPTH_VAR = "__kestra_render_depth";

    private volatile PebbleEngine pebbleEngine;
    private final VariableConfiguration variableConfiguration;

    @Inject
    public VariableRenderer(PebbleEngineFactory pebbleEngineFactory, @Nullable VariableConfiguration variableConfiguration) {
        this.pebbleEngine = pebbleEngineFactory.create();
        this.variableConfiguration = variableConfiguration != null ? variableConfiguration : new VariableConfiguration();
    }

    public void setPebbleEngine(final PebbleEngine pebbleEngine) {
        this.pebbleEngine = pebbleEngine;
    }

    private PebbleEngine pebbleEngine() {
        return this.pebbleEngine;
    }

    public static IllegalVariableEvaluationException properPebbleException(PebbleException initialExtension) {
        if (initialExtension instanceof AttributeNotFoundException current) {
            return new IllegalVariableEvaluationException(
                "Unable to find `" + current.getAttributeName() +
                    "` used in the expression `" + current.getFileName() +
                    "` at line " + current.getLineNumber()
            );
        }

        return new IllegalVariableEvaluationException(initialExtension);
    }

    public String render(String inline, Map<String, Object> variables) throws IllegalVariableEvaluationException {
        return this.render(inline, variables, this.variableConfiguration.getRecursiveRendering());
    }

    public Object renderTyped(String inline, Map<String, Object> variables) throws IllegalVariableEvaluationException {
        return this.render(inline, variables, this.variableConfiguration.getRecursiveRendering(), false);
    }

    public String render(String inline, Map<String, Object> variables, boolean recursive) throws IllegalVariableEvaluationException {
        if (inline == null) {
            return null;
        }
        String result = (String) this.render(inline, variables, recursive, true);
        return result != null ? result : "";
    }

    public Object render(Object inline, Map<String, Object> variables, boolean recursive, boolean stringify) throws IllegalVariableEvaluationException {
        if (inline == null) {
            return null;
        }

        if (inline instanceof String inlineStr && inlineStr.indexOf('{') == -1) {
            // it's not a Pebble template so we short-circuit rendering
            return inline;
        }

        Object render = RenderBudget.run(
            this.variableConfiguration,
            variables,
            () -> recursive ? renderRecursively(inline, variables, stringify) : renderOnce(inline, variables, stringify)
        );

        if (render instanceof String renderStr) {
            return replaceRawBlocks(renderStr, (block, content) -> content);
        }

        return render;
    }

    public Object renderOnce(Object inline, Map<String, Object> variables, boolean stringify) throws IllegalVariableEvaluationException {
        return RenderBudget.run(this.variableConfiguration, variables, () -> doRenderOnce(inline, variables, stringify));
    }

    private Object doRenderOnce(Object inline, Map<String, Object> variables, boolean stringify) throws IllegalVariableEvaluationException {
        Object result = inline;
        Map<String, String> rawBlocks = new HashMap<>();
        if (inline instanceof String inlineStr) {
            // pre-process raw tags
            result = replaceRawBlocks(inlineStr, (block, content) ->
            {
                String placeholder = UUID.randomUUID().toString();
                rawBlocks.put(placeholder, block);
                return placeholder;
            });
        }

        try {
            PebbleTemplate compiledTemplate = this.pebbleEngine().getLiteralTemplate((String) result);
            Map<String, Object> readOnlyVariables = ReadOnlyVariables.of(variables);

            try {
                long maxOutputSize = this.variableConfiguration.getMaxOutputSize();
                OutputWriter writer = stringify ? new JsonWriter(maxOutputSize) : new TypedObjectWriter(maxOutputSize);
                compiledTemplate.evaluate(writer, readOnlyVariables);
                result = ReadOnlyVariables.unwrap(writer.output());
            } catch (IllegalArgumentException e) {
                //can happen in case of mixed type in string
                if (!stringify) {
                    JsonWriter fallbackWriter = new JsonWriter(this.variableConfiguration.getMaxOutputSize());
                    compiledTemplate.evaluate(fallbackWriter, readOnlyVariables);
                    Object rendered = fallbackWriter.output();

                    if (rendered instanceof String renderedString) {
                        result = tryParseJson(renderedString);
                    } else {
                        result = rendered;
                    }
                } else {
                    throw e;
                }
            }

        } catch (OutputLoadingException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            if (e instanceof PebbleException pebbleException) {
                throw properPebbleException(pebbleException);
            }
            throw new IllegalVariableEvaluationException(e);
        }

        if (result instanceof String stringValue && !rawBlocks.isEmpty()) {
            // post-process raw tags
            result = putBackRawBlocks(stringValue, rawBlocks);
        }

        return result;
    }

    private Object tryParseJson(String value) {
        try {
            return JacksonMapper.ofJson().readValue(value, Object.class);
        } catch (Exception ignored) {
            return value;
        }
    }

    private static String putBackRawBlocks(String result, Map<String, String> rawBlocks) {
        Matcher placeholder = RAW_PLACEHOLDER.matcher(result);
        StringBuilder output = new StringBuilder(result.length());
        int position = 0;
        int searchFrom = 0;

        while (placeholder.find(searchFrom)) {
            String block = rawBlocks.get(placeholder.group());
            if (block == null) {
                // Rendered text next to a placeholder can form a UUID that overlaps it.
                searchFrom = placeholder.start() + 1;
                continue;
            }
            output.append(result, position, placeholder.start()).append(block);
            position = placeholder.end();
            searchFrom = position;
        }

        return output.append(result, position, result.length()).toString();
    }

    /**
     * Replaces each raw block with the result of {@code replacement}, called with the whole block and its content.
     */
    private static String replaceRawBlocks(String input, BinaryOperator<String> replacement) {
        Matcher opening = RAW_OPENING_TAG.matcher(input);
        Matcher closing = RAW_CLOSING_TAG.matcher(input);
        StringBuilder output = new StringBuilder(input.length());
        int position = 0;

        // Stopping at the first unclosed tag keeps this linear: a single lazy regex rescans the input for every unclosed tag.
        while (opening.find(position) && closing.find(opening.end())) {
            output.append(input, position, opening.start());
            output.append(replacement.apply(input.substring(opening.start(), closing.end()), input.substring(opening.end(), closing.start())));
            position = closing.end();
        }

        return position == 0 ? input : output.append(input, position, input.length()).toString();
    }

    public Object renderRecursively(Object inline, Map<String, Object> variables, boolean stringify) throws IllegalVariableEvaluationException {
        return this.renderRecursively(0, inline, variables, stringify);
    }

    private Object renderRecursively(int renderingCount, Object inline, Map<String, Object> variables, boolean stringify) throws IllegalVariableEvaluationException {
        if (renderingCount > MAX_RENDERING_AMOUNT) {
            throw new IllegalVariableEvaluationException("Too many rendering attempts");
        }

        Object result = this.renderOnce(inline, variables, stringify);
        if (result == null || Objects.equals(result, inline)) {
            return result;
        }

        return renderRecursively(++renderingCount, result, variables, stringify);
    }

    public Map<String, Object> render(Map<String, Object> in, Map<String, Object> variables) throws IllegalVariableEvaluationException {
        return this.render(in, variables, this.variableConfiguration.getRecursiveRendering());
    }

    public Map<String, Object> render(Map<String, Object> in, Map<String, Object> variables, boolean recursive) throws IllegalVariableEvaluationException {
        Map<String, Object> map = new LinkedHashMap<>();

        for (Map.Entry<String, Object> r : in.entrySet()) {
            String key = this.render(r.getKey(), variables);
            Object value = renderObject(r.getValue(), variables, recursive).orElse(null);

            map.putIfAbsent(
                key,
                value
            );
        }

        return map;
    }

    public Optional<Object> renderObject(Object object, Map<String, Object> variables) throws IllegalVariableEvaluationException {
        return this.renderObject(object, variables, this.variableConfiguration.getRecursiveRendering());
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    public Optional<Object> renderObject(Object object, Map<String, Object> variables, boolean recursive) throws IllegalVariableEvaluationException {
        if (object instanceof Map map) {
            return Optional.of(this.render(map, variables, recursive));
        } else if (object instanceof List list) {
            return Optional.of(this.renderList(list, variables, recursive));
        } else if (object instanceof Set set) {
            return Optional.of(this.render(set, variables, recursive));
        } else if (object instanceof String string) {
            return Optional.ofNullable(this.render(string, variables, recursive, true));
        }

        // Return the given object if it cannot be rendered.
        return Optional.ofNullable(object);
    }

    /**
     * Renders an object while tracking render() nesting depth to prevent infinite recursion.
     */
    public Optional<Object> renderObject(Object object, Map<String, Object> variables, boolean recursive, int renderDepth) throws IllegalVariableEvaluationException {
        variables.put(RENDER_DEPTH_VAR, renderDepth);
        return renderObject(object, variables, recursive);
    }

    public List<Object> renderList(List<Object> list, Map<String, Object> variables) throws IllegalVariableEvaluationException {
        return this.renderList(list, variables, this.variableConfiguration.getRecursiveRendering());
    }

    public List<Object> renderList(List<Object> list, Map<String, Object> variables, boolean recursive) throws IllegalVariableEvaluationException {
        List<Object> result = new ArrayList<>();

        for (Object inline : list) {
            result.add(this.renderObject(inline, variables, recursive).orElse(null));
        }

        return result;
    }

    public List<String> render(List<String> list, Map<String, Object> variables) throws IllegalVariableEvaluationException {
        return this.render(list, variables, this.variableConfiguration.getRecursiveRendering());
    }

    public List<String> render(List<String> list, Map<String, Object> variables, boolean recursive) throws IllegalVariableEvaluationException {
        List<String> result = new ArrayList<>();
        for (String inline : list) {
            result.add(this.render(inline, variables, recursive));
        }

        return result;
    }

    public Set<String> render(Set<String> set, Map<String, Object> variables) throws IllegalVariableEvaluationException {
        return this.render(set, variables, this.variableConfiguration.getRecursiveRendering());
    }

    public Set<String> render(Set<String> list, Map<String, Object> variables, boolean recursive) throws IllegalVariableEvaluationException {
        Set<String> result = new HashSet<>();
        for (String inline : list) {
            result.add(this.render(inline, variables, recursive));
        }

        return result;
    }
}
