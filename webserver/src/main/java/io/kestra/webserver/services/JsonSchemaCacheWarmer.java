package io.kestra.webserver.services;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import io.kestra.core.docs.JsonSchemaCache;
import io.kestra.core.docs.SchemaType;
import io.kestra.core.utils.ExecutorsUtils;

import io.micronaut.context.annotation.Requires;
import io.micronaut.runtime.event.annotation.EventListener;
import io.micronaut.runtime.server.event.ServerStartupEvent;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * Generates the editor JSON schemas in the background, at server startup and after each invalidation of the
 * {@link JsonSchemaCache}, so that the first user does not wait for them.
 */
@Singleton
@Slf4j
@Requires(property = "kestra.server-type", pattern = "(WEBSERVER|STANDALONE)")
@Requires(property = "kestra.webserver.schema-warmup.enabled", notEquals = "false", defaultValue = "true")
public class JsonSchemaCacheWarmer {

    private static final List<SchemaType> WARMED_TYPES = List.of(SchemaType.FLOW, SchemaType.TASK, SchemaType.TRIGGER);
    private static final Duration INVALIDATION_DELAY = Duration.ofSeconds(5);

    private final JsonSchemaCache jsonSchemaCache;
    private final ScheduledExecutorService executor;
    private final Duration invalidationDelay;
    private ScheduledFuture<?> scheduledWarmUp;

    @Inject
    public JsonSchemaCacheWarmer(final JsonSchemaCache jsonSchemaCache, final ExecutorsUtils executorsUtils) {
        this(jsonSchemaCache, executorsUtils, INVALIDATION_DELAY);
    }

    JsonSchemaCacheWarmer(final JsonSchemaCache jsonSchemaCache, final ExecutorsUtils executorsUtils, final Duration invalidationDelay) {
        this.jsonSchemaCache = jsonSchemaCache;
        this.executor = executorsUtils.singleThreadScheduledExecutor("schema-warmup");
        this.invalidationDelay = invalidationDelay;
    }

    @EventListener
    public void onServerStartup(final ServerStartupEvent event) {
        jsonSchemaCache.addInvalidationListener(() -> schedule(invalidationDelay));
        schedule(Duration.ZERO);
    }

    @PreDestroy
    public synchronized void close() {
        executor.shutdownNow();
    }

    // Replacing the pending run merges invalidations that arrive close together.
    private synchronized void schedule(final Duration delay) {
        if (executor.isShutdown()) {
            return;
        }
        if (scheduledWarmUp != null) {
            scheduledWarmUp.cancel(false);
        }
        scheduledWarmUp = executor.schedule(this::warmUp, delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void warmUp() {
        for (SchemaType type : WARMED_TYPES) {
            // A generation cannot be interrupted, so shutdown is only honoured between two of them.
            if (executor.isShutdown()) {
                return;
            }
            try {
                jsonSchemaCache.getSchemaForType(type, false);
            } catch (Throwable e) {
                log.warn("Cannot warm up the JSON schema for type '{}'.", type, e);
            }
        }
    }
}
