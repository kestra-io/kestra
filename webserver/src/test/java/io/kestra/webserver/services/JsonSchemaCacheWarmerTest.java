package io.kestra.webserver.services;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.kestra.core.docs.JsonSchemaCache;
import io.kestra.core.docs.JsonSchemaGenerator;
import io.kestra.core.docs.SchemaType;
import io.kestra.core.plugins.PluginRegistry;
import io.kestra.core.utils.ExecutorsUtils;

import io.micronaut.runtime.server.event.ServerStartupEvent;

import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JsonSchemaCacheWarmerTest {

    private final JsonSchemaGenerator generator = mock(JsonSchemaGenerator.class);
    private JsonSchemaCache cache;
    private JsonSchemaCacheWarmer warmer;

    @BeforeEach
    void setUp() {
        when(generator.schemas(any(), anyBoolean())).thenReturn(Map.of());
        cache = new JsonSchemaCache(generator, mock(PluginRegistry.class));
        ExecutorsUtils executorsUtils = mock(ExecutorsUtils.class);
        when(executorsUtils.singleThreadScheduledExecutor(any())).thenReturn(Executors.newSingleThreadScheduledExecutor());
        warmer = new JsonSchemaCacheWarmer(cache, executorsUtils, Duration.ofMillis(100));
    }

    @AfterEach
    void tearDown() {
        warmer.close();
    }

    @Test
    void shouldNotGenerateOnRequestAfterTheWarmUp() {
        // Given
        warmer.onServerStartup(mock(ServerStartupEvent.class));
        awaitGenerations(3);
        clearInvocations(generator);

        // When
        cache.getSchemaForType(SchemaType.FLOW, false);
        cache.getSchemaForType(SchemaType.TASK, false);
        cache.getSchemaForType(SchemaType.TRIGGER, false);

        // Then
        verify(generator, never()).schemas(any(), anyBoolean());
    }

    @Test
    void shouldWarmUpOnceAgainAfterSeveralInvalidations() {
        // Given
        warmer.onServerStartup(mock(ServerStartupEvent.class));
        awaitGenerations(3);
        clearInvocations(generator);

        // When
        cache.clear();
        cache.clear();
        cache.clear();

        // Then
        awaitGenerations(3);
        verify(generator, after(500).times(3)).schemas(any(), anyBoolean());
    }

    private void awaitGenerations(int count) {
        await().atMost(Duration.ofSeconds(10))
            .untilAsserted(() -> verify(generator, times(count)).schemas(any(), anyBoolean()));
    }
}
