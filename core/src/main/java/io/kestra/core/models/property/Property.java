package io.kestra.core.models.property;

import java.io.IOException;
import java.io.Serial;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.deser.ContextualDeserializer;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import com.fasterxml.jackson.databind.ser.std.StdSerializer;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextProperty;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.PebbleUtil;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;

import static io.kestra.core.utils.Rethrow.throwFunction;

/**
 * Define a plugin property that will be rendered and converted to a target type at use time.
 *
 * @param <T> the target type of the property
 */
@JsonDeserialize(using = Property.PropertyDeserializer.class)
@JsonSerialize(using = Property.PropertySerializer.class)
@tools.jackson.databind.annotation.JsonDeserialize(using = Property.Jackson3PropertyDeserializer.class)
@tools.jackson.databind.annotation.JsonSerialize(using = Property.Jackson3PropertySerializer.class)
@Schema(
    oneOf = {
        Object.class,
        String.class
    }
)
public class Property<T> {
    // By default, durations are stored as numbers.
    // We cannot change that globally, as in JDBC/Elastic 'execution.state.duration' must be a number to be able to aggregate them.
    // So we only change it here to be used for Property.of().
    private static final ObjectMapper MAPPER = JacksonMapper.ofJson()
        .copy()
        .configure(SerializationFeature.WRITE_DURATIONS_AS_TIMESTAMPS, false);
    private static final String RENDERED = "rendered";
    // Reads a rendered value: the properties nested in it hold data, so they must not be evaluated.
    private static final ObjectMapper RENDERED_MAPPER = MAPPER.copy();
    static {
        RENDERED_MAPPER.setConfig(RENDERED_MAPPER.getDeserializationConfig().withAttribute(RENDERED, true));
    }

    private final boolean skipCache;
    private String expression;
    private T value;
    private volatile Rendered<T> rendered;
    // The T of the field this property was read into, when Jackson knows it.
    private transient JavaType declaredType;

    @Builder
    Property(boolean skipCache, String expression, T value) {
        this.skipCache = skipCache;
        this.expression = expression;
        this.value = value;
    }

    private Property(String expression) {
        this(expression, false);
    }

    private Property(String expression, boolean skipCache) {
        this.expression = expression;
        this.skipCache = skipCache;
    }

    String getExpression() {
        return expression;
    }

    // The literal converted to its declared type, as rendering would; null when that is not possible.
    Object literalValue() {
        if (declaredType == null) {
            return null;
        }
        try {
            return deserialize(expression, declaredType);
        } catch (IllegalVariableEvaluationException e) {
            return null;
        }
    }

    /**
     * Returns a new {@link Property} with no cached rendered value,
     * so that the next render will evaluate its original Pebble expression.
     * Only needed to render the property again with the same context and different additional variables.
     * A property built with {@link #ofValue(Object)} has nothing to render and is returned as is.
     *
     * @return a {@link Property} without a pre-rendered value
     */
    public Property<T> skipCache() {
        return value != null ? this : new Property<>(expression, true);
    }

    /**
     * Build a new Property object with a value already set.<br>
     * <p>
     * A property build with this method will always return the value passed at build time, no rendering will be done.
     * <p>
     * Use {@link #ofExpression(String)} to build a property with a Pebble expression instead.
     */
    public static <V> Property<V> ofValue(V value) {
        // trick the serializer so the property would not be null at deserialization time
        String expression;
        if (value instanceof Map<?, ?> || value instanceof List<?>) {
            try {
                expression = MAPPER.writeValueAsString(value);
            } catch (JsonProcessingException e) {
                throw new IllegalArgumentException(e);
            }
        } else {
            try {
                expression = MAPPER.convertValue(value, String.class);
            } catch (IllegalArgumentException e) {
                // if it fails, try with writeValueAsString instead
                try {
                    expression = MAPPER.writeValueAsString(value);
                } catch (JsonProcessingException e2) {
                    throw new IllegalArgumentException(e2);
                }
            }
        }

        Property<V> p = new Property<>(expression);
        p.value = value;
        return p;
    }

    /**
     * Build a new Property object with a Pebble expression.<br>
     * This property object will not cache its rendered value.
     * <p>
     * Use {@link #ofValue(Object)} to build a property with a value instead.
     */
    public static <V> Property<V> ofExpression(@NotNull String expression) {
        Objects.requireNonNull(expression, "'expression' is required");
        if (!expression.contains("{")) {
            throw new IllegalArgumentException("'expression' must be a valid Pebble expression");
        }

        return new Property<>(expression, true);
    }

    /**
     * Render a property, then convert it to its target type.<br>
     * <p>
     * This method is designed to be used only by the {@link RunContextProperty}.
     *
     * @see RunContextProperty#as(Class)
     */
    public static <T> T as(Property<T> property, PropertyContext context, Class<T> clazz) throws IllegalVariableEvaluationException {
        return as(property, context, clazz, Map.of());
    }

    /**
     * Render a property with additional variables, then convert it to its target type.<br>
     * <p>
     * This method is designed to be used only by the {@link RunContextProperty}.
     *
     * @see RunContextProperty#as(Class, Map)
     */
    public static <T> T as(Property<T> property, PropertyContext context, Class<T> clazz, Map<String, Object> variables) throws IllegalVariableEvaluationException {
        T result = property.cachedValue(context);
        if (result == null) {
            String rendered = context.render(property.expression, variables);
            result = deserialize(rendered, clazz);
            property.cache(context, result);
        }

        return result;
    }

    private static <T> T deserialize(Object rendered, Class<T> clazz) throws IllegalVariableEvaluationException {
        try {
            return RENDERED_MAPPER.convertValue(rendered, clazz);
        } catch (IllegalArgumentException e) {
            if (rendered instanceof String str) {
                try {
                    return RENDERED_MAPPER.readValue(str, clazz);
                } catch (JsonProcessingException ex) {
                    throw new IllegalVariableEvaluationException(ex);
                }
            }

            throw new IllegalVariableEvaluationException(e);
        }
    }

    private static <T> T deserialize(Object rendered, JavaType type) throws IllegalVariableEvaluationException {
        try {
            return RENDERED_MAPPER.convertValue(rendered, type);
        } catch (IllegalArgumentException e) {
            if (rendered instanceof String str) {
                try {
                    return RENDERED_MAPPER.readValue(str, type);
                } catch (JsonProcessingException ex) {
                    throw new IllegalVariableEvaluationException(ex);
                }
            }

            throw new IllegalVariableEvaluationException(e);
        }
    }

    /**
     * Render a property then convert it as a list of target type.<br>
     * <p>
     * This method is designed to be used only by the {@link RunContextProperty}.
     *
     * @see RunContextProperty#asList(Class)
     */
    public static <T, I> T asList(Property<T> property, PropertyContext context, Class<I> itemClazz) throws IllegalVariableEvaluationException {
        return asList(property, context, itemClazz, Map.of());
    }

    /**
     * Render a property with additional variables, then convert it as a list of target type.<br>
     * <p>
     * This method is designed to be used only by the {@link RunContextProperty}.
     *
     * @see RunContextProperty#asList(Class, Map)
     */
    @SuppressWarnings("unchecked")
    public static <T, I> T asList(Property<T> property, PropertyContext context, Class<I> itemClazz, Map<String, Object> variables) throws IllegalVariableEvaluationException {
        T result = property.cachedValue(context);
        if (result == null) {
            JavaType type = MAPPER.getTypeFactory().constructCollectionLikeType(List.class, itemClazz);
            String trimmedExpression = property.expression.trim();
            // We need to detect if the expression is already a list or if it's a pebble expression (for eg. referencing a variable containing a list).
            // Doing that allows us to, if it's an expression, first render then read it as a list.
            if (PebbleUtil.startsWithOpeningBlockDelimiter(trimmedExpression) && PebbleUtil.endsWithClosingBlockDelimiter(trimmedExpression)) {
                result = deserialize(context.render(property.expression, variables), type);
            }
            // Otherwise, if it's already a list, we read it as a list first then render it from run context which handle list rendering by rendering each item of the list
            else {
                List<?> asRawList = deserialize(property.expression, List.class);
                result = (T) asRawList.stream()
                    .map(throwFunction(item ->
                    {
                        Object rendered = null;
                        if (item instanceof String str) {
                            rendered = context.render(str, variables);
                        } else if (item instanceof Map map) {
                            rendered = context.render(map, variables);
                        }

                        if (rendered != null) {
                            return deserialize(rendered, itemClazz);
                        }

                        return item;
                    }))
                    .toList();
            }
            property.cache(context, result);
        }

        return result;
    }

    /**
     * Read a list property that holds no Pebble expression as a whole, without rendering it or caching anything on it.
     * Items may still contain Pebble expressions, and stay unrendered.
     *
     * @return the items, or empty when the property is null or is itself a Pebble expression
     */
    public static <I> Optional<List<I>> asStaticList(Property<List<I>> property, Class<I> itemClazz) throws IllegalVariableEvaluationException {
        if (property == null || property.expression == null) {
            return Optional.empty();
        }

        String trimmedExpression = property.expression.trim();
        if (PebbleUtil.startsWithOpeningBlockDelimiter(trimmedExpression) && PebbleUtil.endsWithClosingBlockDelimiter(trimmedExpression)) {
            return Optional.empty();
        }

        try {
            return Optional.ofNullable(MAPPER.readValue(trimmedExpression, MAPPER.getTypeFactory().constructCollectionLikeType(List.class, itemClazz)));
        } catch (JsonProcessingException e) {
            throw new IllegalVariableEvaluationException(e);
        }
    }

    /**
     * Render a property then convert it as a map of target types.<br>
     * <p>
     * This method is designed to be used only by the {@link RunContextProperty}.
     *
     * @see RunContextProperty#asMap(Class, Class)
     */
    public static <T, K, V> T asMap(Property<T> property, RunContext runContext, Class<K> keyClass, Class<V> valueClass) throws IllegalVariableEvaluationException {
        return asMap(property, runContext, keyClass, valueClass, Map.of());
    }

    /**
     * Render a property with additional variables, then convert it as a map of target types.<br>
     * <p>
     * This method is safe to be used as many times as you want as the rendering and conversion will be cached for this run context.
     *
     * @see RunContextProperty#asMap(Class, Class, Map)
     */
    @SuppressWarnings({ "rawtypes", "unchecked" })
    public static <T, K, V> T asMap(Property<T> property, RunContext runContext, Class<K> keyClass, Class<V> valueClass, Map<String, Object> variables)
        throws IllegalVariableEvaluationException {
        T result = property.cachedValue(runContext);
        if (result == null) {
            JavaType targetMapType = MAPPER.getTypeFactory().constructMapType(Map.class, keyClass, valueClass);

            try {
                String trimmedExpression = property.expression.trim();
                // We need to detect if the expression is already a map or if it's a pebble expression (for eg. referencing a variable containing a map).
                // Doing that allows us to, if it's an expression, first render then read it as a map.
                if (PebbleUtil.startsWithOpeningBlockDelimiter(trimmedExpression) && PebbleUtil.endsWithClosingBlockDelimiter(trimmedExpression)) {
                    result = deserialize(runContext.render(property.expression, variables), targetMapType);
                }
                // Otherwise if it's already a map we read it as a map first then render it from run context which handle map rendering by rendering each entry of the map (otherwise it will fail with nested expressions in values for eg.)
                else {
                    Map asRawMap = MAPPER.readValue(property.expression, Map.class);
                    result = deserialize(runContext.render(asRawMap, variables), targetMapType);
                }
            } catch (JsonProcessingException e) {
                throw new IllegalVariableEvaluationException(e);
            }
            property.cache(runContext, result);
        }

        return result;
    }

    @Override
    public String toString() {
        return expression != null ? expression : Objects.toString(value);
    }

    @Override
    public boolean equals(Object o) {
        if (o == null || getClass() != o.getClass())
            return false;
        Property<?> property = (Property<?>) o;
        return Objects.equals(expression, property.expression);
    }

    @Override
    public int hashCode() {
        return Objects.hash(expression);
    }

    // used only by the value extractor
    T getValue() {
        Rendered<T> current = rendered;
        return current != null ? current.value() : value;
    }

    private T cachedValue(PropertyContext context) {
        if (skipCache) {
            return null;
        }
        if (value != null) {
            return value;
        }

        Rendered<T> current = rendered;
        return current != null && current.context().get() == context ? current.value() : null;
    }

    private void cache(PropertyContext context, T result) {
        rendered = new Rendered<>(new WeakReference<>(context), result);
    }

    private record Rendered<T>(WeakReference<PropertyContext> context, T value) {
    }

    /**
     * Jackson 2 counterpart of {@link Jackson3PropertyDeserializer}.
     */
    static class PropertyDeserializer extends StdDeserializer<Property<?>> implements ContextualDeserializer {
        @Serial
        private static final long serialVersionUID = 1L;

        private final JavaType declaredType;

        protected PropertyDeserializer() {
            this(null);
        }

        private PropertyDeserializer(JavaType declaredType) {
            super(Property.class);
            this.declaredType = declaredType;
        }

        @Override
        public JsonDeserializer<?> createContextual(DeserializationContext ctxt, BeanProperty property) {
            JavaType type = ctxt.getContextualType();
            if (type == null && property != null) {
                type = property.getType();
            }
            return new PropertyDeserializer(type != null && type.hasRawClass(Property.class) ? type.containedType(0) : null);
        }

        @Override
        public Property<?> deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
            String s;
            if (p.isExpectedStartArrayToken()) {
                List<Object> list = p.readValueAs(JacksonMapper.LIST_TYPE_REFERENCE);
                s = MAPPER.writeValueAsString(list);
            } else if (p.isExpectedStartObjectToken()) {
                Map<String, Object> list = p.readValueAs(JacksonMapper.MAP_TYPE_REFERENCE);
                s = MAPPER.writeValueAsString(list);
            } else {
                s = p.getValueAsString();
            }
            if (ctxt.getAttribute(RENDERED) != null) {
                return ofRendered(s);
            }
            Property<?> property = new Property<>(s);
            property.declaredType = declaredType;
            return property;
        }

        private Property<?> ofRendered(String rendered) throws IOException {
            try {
                Object value;
                if (declaredType == null) {
                    value = rendered;
                } else if (declaredType.hasRawClass(List.class)) {
                    // An object item rendered from an expression is a JSON string, which can only be read on its own.
                    value = ListUtils.emptyOnNull(Property.deserialize(rendered, List.class)).stream()
                        .map(throwFunction(item -> Property.deserialize(item, declaredType.getContentType())))
                        .toList();
                } else {
                    value = Property.deserialize(rendered, declaredType);
                }
                return value == null ? new Property<>(null) : ofValue(value);
            } catch (IllegalVariableEvaluationException e) {
                throw new IOException(e);
            }
        }
    }

    /**
     * Jackson 2 counterpart of {@link Jackson3PropertySerializer}.
     */
    @SuppressWarnings("rawtypes")
    static class PropertySerializer extends StdSerializer<Property> {
        @Serial
        private static final long serialVersionUID = 1L;

        protected PropertySerializer() {
            super(Property.class);
        }

        @Override
        public void serialize(Property value, JsonGenerator gen, SerializerProvider provider) throws IOException {
            gen.writeString(value.getExpression());
        }
    }

    /**
     * Jackson 3 counterpart of {@link PropertyDeserializer}, used by Micronaut's HTTP mapper.
     */
    static class Jackson3PropertyDeserializer extends tools.jackson.databind.deser.std.StdDeserializer<Property<?>> {
        protected Jackson3PropertyDeserializer() {
            super(Property.class);
        }

        @Override
        public Property<?> deserialize(tools.jackson.core.JsonParser p, tools.jackson.databind.DeserializationContext ctxt) {
            String s;
            // The expression is stored as a string, so the parsed structure is re-serialized with the Jackson 2
            // MAPPER above to keep the exact same expression form on both mappers.
            if (p.isExpectedStartArrayToken()) {
                s = writeExpression(ctxt.readValue(p, List.class));
            } else if (p.isExpectedStartObjectToken()) {
                s = writeExpression(ctxt.readValue(p, Map.class));
            } else {
                s = p.getValueAsString();
            }
            return new Property<>(s);
        }

        private static String writeExpression(Object parsed) {
            try {
                return MAPPER.writeValueAsString(parsed);
            } catch (JsonProcessingException e) {
                // Jackson 3's deserialize() cannot propagate Jackson 2's checked exception.
                throw new IllegalArgumentException("Cannot serialize the property value as an expression.", e);
            }
        }
    }

    /**
     * Jackson 3 counterpart of {@link PropertySerializer}, used by Micronaut's HTTP mapper.
     */
    @SuppressWarnings("rawtypes")
    static class Jackson3PropertySerializer extends tools.jackson.databind.ser.std.StdSerializer<Property> {
        protected Jackson3PropertySerializer() {
            super(Property.class);
        }

        @Override
        public void serialize(Property value, tools.jackson.core.JsonGenerator gen, tools.jackson.databind.SerializationContext context) {
            gen.writeString(value.getExpression());
        }
    }
}
