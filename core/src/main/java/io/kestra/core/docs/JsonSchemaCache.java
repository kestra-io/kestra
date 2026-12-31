package io.kestra.core.docs;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import io.kestra.core.models.dashboards.Dashboard;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.plugins.PluginRegistry;
import io.kestra.core.serializers.JacksonMapper;

import jakarta.inject.Singleton;

/**
 * Service for getting schemas.
 */
@Singleton
public class JsonSchemaCache {
    // In serialized characters: about 4 MB of JSON, measured at 10 to 14 MB of heap. An evicted definition costs milliseconds to generate again.
    static final long MAX_DEFINITIONS_SIZE = 4_000_000;
    private static final ObjectMapper MAPPER = JacksonMapper.ofJson();
    private static final Set<SchemaType> STUBBABLE_TYPES = Set.of(SchemaType.FLOW, SchemaType.TASK, SchemaType.TRIGGER);

    private final JsonSchemaGenerator jsonSchemaGenerator;
    private final PluginRegistry pluginRegistry;

    private final ConcurrentMap<CacheKey, Map<String, Object>> schemaCache = new ConcurrentHashMap<>();
    private final ConcurrentMap<SchemaType, Map<String, Object>> propertiesCache = new ConcurrentHashMap<>();
    private final ConcurrentMap<CacheKey, Map<String, Object>> stubSchemaCache = new ConcurrentHashMap<>();
    private final Cache<DefinitionsKey, Map<String, Object>> definitionsCache = Caffeine.newBuilder()
        .maximumWeight(MAX_DEFINITIONS_SIZE)
        .<DefinitionsKey, Map<String, Object>> weigher((key, definitions) -> serializedSize(definitions))
        .build();
    private final Object definitionsGeneration = new Object();

    private final Map<SchemaType, Class<?>> classesBySchemaType = new EnumMap<>(SchemaType.class);

    // Hash of the plugin registry the cached schemas were generated from. When the registry changes
    // (a plugin is installed or removed at runtime) the cached schemas become stale and must be dropped,
    // otherwise the editor keeps completing/validating against a schema missing the new plugin (#12102).
    private final AtomicLong cachedRegistryHash = new AtomicLong(Long.MIN_VALUE);

    /**
     * Creates a new {@link JsonSchemaCache} instance.
     *
     * @param jsonSchemaGenerator The {@link JsonSchemaGenerator}.
     * @param pluginRegistry      The {@link PluginRegistry} whose content the cached schemas depend on.
     */
    public JsonSchemaCache(final JsonSchemaGenerator jsonSchemaGenerator, final PluginRegistry pluginRegistry) {
        this.jsonSchemaGenerator = Objects.requireNonNull(jsonSchemaGenerator, "JsonSchemaGenerator cannot be null");
        this.pluginRegistry = Objects.requireNonNull(pluginRegistry, "PluginRegistry cannot be null");
        registerClassForType(SchemaType.FLOW, Flow.class);
        registerClassForType(SchemaType.TASK, Task.class);
        registerClassForType(SchemaType.TRIGGER, AbstractTrigger.class);
        registerClassForType(SchemaType.DASHBOARD, Dashboard.class);
    }

    /** Returns the schema compacted by {@link JsonSchemaCompactor}, so a consumer must resolve {@code $ref}; the same instance until the registry changes. */
    public Map<String, Object> getSchemaForType(final SchemaType type,
        final boolean arrayOf) {
        invalidateIfPluginRegistryChanged();
        return schemaCache.computeIfAbsent(new CacheKey(type, arrayOf), key ->
        {

            Class<?> cls = Optional.ofNullable(classesBySchemaType.get(type))
                .orElseThrow(() -> new IllegalArgumentException("Cannot found schema for type '" + type + "'"));
            return JsonSchemaCompactor.compact(jsonSchemaGenerator.schemas(cls, arrayOf));
        });
    }

    /** Same as {@link #getSchemaForType}, with the tasks and triggers of a flow, task or trigger schema reduced to stubs. */
    public Map<String, Object> getStubSchemaForType(final SchemaType type, final boolean arrayOf) {
        if (!STUBBABLE_TYPES.contains(type)) {
            return getSchemaForType(type, arrayOf);
        }
        invalidateIfPluginRegistryChanged();
        return stubSchemaCache.computeIfAbsent(new CacheKey(type, arrayOf), key ->
        {
            Class<?> cls = classesBySchemaType.get(type);
            return JsonSchemaCompactor.compact(jsonSchemaGenerator.schemasWithStubs(cls, arrayOf, Set.of()));
        });
    }

    /** The definitions completing the stubs of the task or trigger named {@code typeName}, see {@link JsonSchemaGenerator#definitionsOf}. */
    public Map<String, Object> getDefinitionsOf(final String typeName) {
        invalidateIfPluginRegistryChanged();
        // The hash keeps a generation racing with a plugin change from being served afterwards.
        DefinitionsKey key = new DefinitionsKey(pluginRegistry.hash(), typeName);
        Map<String, Object> cached = definitionsCache.getIfPresent(key);
        if (cached != null) {
            return cached;
        }
        // One at a time, so that a flow using many types cannot cause a memory peak.
        synchronized (definitionsGeneration) {
            return definitionsCache.get(key, ignored -> jsonSchemaGenerator.definitionsOf(typeName));
        }
    }

    public Map<String, Object> getPropertiesForType(final SchemaType type) {
        invalidateIfPluginRegistryChanged();
        return propertiesCache.computeIfAbsent(type, key ->
        {

            Class<?> cls = Optional.ofNullable(classesBySchemaType.get(type))
                .orElseThrow(() -> new IllegalArgumentException("Cannot found properties for type '" + type + "'"));
            return jsonSchemaGenerator.properties(null, cls);
        });
    }

    // must be public as it's used in EE
    public void registerClassForType(final SchemaType type, final Class<?> clazz) {
        classesBySchemaType.put(type, clazz);
    }

    /**
     * Drops the cached schemas if the plugin registry changed since they were generated, so that a plugin
     * added or removed at runtime is reflected on the next request.
     */
    private void invalidateIfPluginRegistryChanged() {
        final long current = pluginRegistry.hash();
        final long previous = cachedRegistryHash.get();
        if (previous != current && cachedRegistryHash.compareAndSet(previous, current)) {
            clear();
        }
    }

    public void clear() {
        schemaCache.clear();
        propertiesCache.clear();
        stubSchemaCache.clear();
        definitionsCache.invalidateAll();
    }

    long definitionsSize() {
        definitionsCache.cleanUp();
        return definitionsCache.policy().eviction().orElseThrow().weightedSize().orElse(0);
    }

    private static int serializedSize(Map<String, Object> definitions) {
        try {
            return MAPPER.writeValueAsString(definitions).length();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Unable to serialize plugin schema definitions.", e);
        }
    }

    private record CacheKey(SchemaType type, boolean arrayOf) {
    }

    private record DefinitionsKey(long registryHash, String typeName) {
    }
}
