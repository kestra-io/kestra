package io.kestra.core.docs;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import io.kestra.core.models.dashboards.Dashboard;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.plugins.PluginRegistry;

import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * Service for getting schemas.
 */
@Singleton
@Slf4j
public class JsonSchemaCache {

    private final JsonSchemaGenerator jsonSchemaGenerator;
    private final PluginRegistry pluginRegistry;

    // Futures rather than computeIfAbsent, so that clear() does not block behind a running generation.
    private final ConcurrentMap<CacheKey, CompletableFuture<Map<String, Object>>> schemaCache = new ConcurrentHashMap<>();
    private final ConcurrentMap<SchemaType, CompletableFuture<Map<String, Object>>> propertiesCache = new ConcurrentHashMap<>();
    private final List<Runnable> invalidationListeners = new CopyOnWriteArrayList<>();

    private final Map<SchemaType, Class<?>> classesBySchemaType = new EnumMap<>(SchemaType.class);

    // Hash of the plugin registry the cached schemas were generated from. When the registry changes
    // (a plugin is installed or removed at runtime) the cached schemas become stale and must be dropped,
    // otherwise the editor keeps completing/validating against a schema missing the new plugin (#12102).
    private final AtomicLong cachedRegistryHash = new AtomicLong(Long.MIN_VALUE);

    /**
     * Creates a new {@link JsonSchemaCache} instance.
     *
     * @param jsonSchemaGenerator The {@link JsonSchemaGenerator}.
     * @param pluginRegistry The {@link PluginRegistry} whose content the cached schemas depend on.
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
        return getOrGenerate(schemaCache, new CacheKey(type, arrayOf), () ->
        {
            Class<?> cls = Optional.ofNullable(classesBySchemaType.get(type))
                .orElseThrow(() -> new IllegalArgumentException("Cannot found schema for type '" + type + "'"));
            long start = System.currentTimeMillis();
            Map<String, Object> schema = JsonSchemaCompactor.compact(jsonSchemaGenerator.schemas(cls, arrayOf));
            log.info("Generated the JSON schema for type '{}' (arrayOf={}) in {} ms.", type, arrayOf, System.currentTimeMillis() - start);
            return schema;
        });
    }

    public Map<String, Object> getPropertiesForType(final SchemaType type) {
        invalidateIfPluginRegistryChanged();
        return getOrGenerate(propertiesCache, type, () ->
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
     * Registers a listener called after the cached schemas are dropped. It runs on the thread that invalidates the
     * cache while holding its lock, so it must return quickly.
     */
    public void addInvalidationListener(final Runnable listener) {
        invalidationListeners.add(Objects.requireNonNull(listener));
    }

    /**
     * Drops the cached schemas if the plugin registry changed since they were generated, so that a plugin
     * added or removed at runtime is reflected on the next request.
     */
    private void invalidateIfPluginRegistryChanged() {
        final long current = pluginRegistry.hash();
        if (cachedRegistryHash.get() == current) {
            return;
        }
        synchronized (this) {
            final long previous = cachedRegistryHash.get();
            if (previous == Long.MIN_VALUE) {
                cachedRegistryHash.set(current);
            } else if (previous != current) {
                clear();
            }
        }
    }

    public synchronized void clear() {
        // Recorded so that the next request does not invalidate a second time for the same registry change.
        final long hash = pluginRegistry.hash();
        schemaCache.clear();
        propertiesCache.clear();
        cachedRegistryHash.set(hash);
        invalidationListeners.forEach(Runnable::run);
    }

    private static <K> Map<String, Object> getOrGenerate(final ConcurrentMap<K, CompletableFuture<Map<String, Object>>> cache,
        final K key,
        final Supplier<Map<String, Object>> generator) {
        final CompletableFuture<Map<String, Object>> created = new CompletableFuture<>();
        final CompletableFuture<Map<String, Object>> existing = cache.putIfAbsent(key, created);
        if (existing != null) {
            return join(existing);
        }
        try {
            final Map<String, Object> value = generator.get();
            created.complete(value);
            return value;
        } catch (RuntimeException | Error e) {
            cache.remove(key, created);
            created.completeExceptionally(e);
            throw e;
        }
    }

    private static Map<String, Object> join(final CompletableFuture<Map<String, Object>> future) {
        try {
            return future.join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            if (e.getCause() instanceof Error cause) {
                throw cause;
            }
            throw e;
        }
    }

    private record CacheKey(SchemaType type, boolean arrayOf) {
    }
}
