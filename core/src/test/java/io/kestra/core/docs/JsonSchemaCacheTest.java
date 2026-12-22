package io.kestra.core.docs;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.kestra.core.plugins.PluginRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JsonSchemaCacheTest {

    @Test
    void shouldServeFromCacheWhenPluginRegistryUnchanged() {
        // Given
        JsonSchemaGenerator generator = mock(JsonSchemaGenerator.class);
        PluginRegistry registry = mock(PluginRegistry.class);
        when(generator.schemas(any(), anyBoolean())).thenReturn(Map.of("version", "1"));
        when(registry.hash()).thenReturn(1L);
        JsonSchemaCache cache = new JsonSchemaCache(generator, registry);

        // When
        cache.getSchemaForType(SchemaType.FLOW, false);
        cache.getSchemaForType(SchemaType.FLOW, false);

        // Then: the schema is generated only once while the registry hash is stable
        verify(generator, times(1)).schemas(any(), anyBoolean());
    }

    @Test
    void shouldRebuildSchemaWhenPluginRegistryChanges() {
        // Given: a registry whose content (hash) changes between calls, e.g. a plugin installed at runtime
        JsonSchemaGenerator generator = mock(JsonSchemaGenerator.class);
        PluginRegistry registry = mock(PluginRegistry.class);
        when(generator.schemas(any(), anyBoolean()))
            .thenReturn(Map.of("version", "1"))
            .thenReturn(Map.of("version", "2"));
        when(registry.hash()).thenReturn(1L, 1L, 2L);
        JsonSchemaCache cache = new JsonSchemaCache(generator, registry);

        // When
        Map<String, Object> first = cache.getSchemaForType(SchemaType.FLOW, false);
        Map<String, Object> cached = cache.getSchemaForType(SchemaType.FLOW, false);
        Map<String, Object> afterChange = cache.getSchemaForType(SchemaType.FLOW, false);

        // Then: unchanged hash serves the cached schema, changed hash regenerates it
        assertThat(first).containsEntry("version", "1");
        assertThat(cached).containsEntry("version", "1");
        assertThat(afterChange).containsEntry("version", "2");
        verify(generator, times(2)).schemas(any(), anyBoolean());
    }

    @Test
    void shouldGenerateOnceForConcurrentCallers() throws Exception {
        // Given
        CountDownLatch release = new CountDownLatch(1);
        JsonSchemaGenerator generator = mock(JsonSchemaGenerator.class);
        when(generator.schemas(any(), anyBoolean())).thenAnswer(invocation -> blockOn(release, "1"));
        JsonSchemaCache cache = new JsonSchemaCache(generator, mock(PluginRegistry.class));
        CompletableFuture<Map<String, Object>> first = schemaOnNewThread(cache);
        awaitGenerations(generator, 1);

        // When
        AtomicInteger waiting = new AtomicInteger();
        CompletableFuture<Map<String, Object>> second = CompletableFuture.supplyAsync(() ->
        {
            waiting.incrementAndGet();
            return cache.getSchemaForType(SchemaType.FLOW, false);
        }, runnable -> Thread.ofPlatform().start(runnable));
        await().atMost(Duration.ofSeconds(10)).until(() -> waiting.get() == 1);
        release.countDown();

        // Then
        assertThat(second.get(10, TimeUnit.SECONDS)).isSameAs(first.get(10, TimeUnit.SECONDS));
        verify(generator, times(1)).schemas(any(), anyBoolean());
    }

    @Test
    void shouldNotBlockNorServeTheStaleSchemaWhenClearedDuringAGeneration() throws Exception {
        // Given
        CountDownLatch release = new CountDownLatch(1);
        JsonSchemaGenerator generator = mock(JsonSchemaGenerator.class);
        when(generator.schemas(any(), anyBoolean()))
            .thenAnswer(invocation -> blockOn(release, "stale"))
            .thenReturn(Map.of("version", "fresh"));
        JsonSchemaCache cache = new JsonSchemaCache(generator, mock(PluginRegistry.class));
        CompletableFuture<Map<String, Object>> first = schemaOnNewThread(cache);
        awaitGenerations(generator, 1);

        // When
        CompletableFuture.runAsync(cache::clear).get(10, TimeUnit.SECONDS);
        Map<String, Object> afterClear = cache.getSchemaForType(SchemaType.FLOW, false);
        release.countDown();
        first.get(10, TimeUnit.SECONDS);

        // Then
        assertThat(afterClear).containsEntry("version", "fresh");
        assertThat(cache.getSchemaForType(SchemaType.FLOW, false)).isSameAs(afterClear);
    }

    @Test
    void shouldRetryAfterAFailedGeneration() {
        // Given
        JsonSchemaGenerator generator = mock(JsonSchemaGenerator.class);
        when(generator.schemas(any(), anyBoolean()))
            .thenThrow(new IllegalStateException("boom"))
            .thenReturn(Map.of("version", "1"));
        JsonSchemaCache cache = new JsonSchemaCache(generator, mock(PluginRegistry.class));

        // When
        assertThatThrownBy(() -> cache.getSchemaForType(SchemaType.FLOW, false)).isExactlyInstanceOf(IllegalStateException.class);

        // Then
        assertThat(cache.getSchemaForType(SchemaType.FLOW, false)).containsEntry("version", "1");
    }

    @Test
    void shouldNotifyOnceForOneRegistryChange() {
        // Given
        JsonSchemaGenerator generator = mock(JsonSchemaGenerator.class);
        when(generator.schemas(any(), anyBoolean())).thenReturn(Map.of());
        PluginRegistry registry = mock(PluginRegistry.class);
        when(registry.hash()).thenReturn(1L);
        JsonSchemaCache cache = new JsonSchemaCache(generator, registry);
        AtomicInteger notifications = new AtomicInteger();
        cache.addInvalidationListener(notifications::incrementAndGet);
        cache.getSchemaForType(SchemaType.FLOW, false);
        assertThat(notifications).hasValue(0);

        // When
        when(registry.hash()).thenReturn(2L);
        cache.clear();
        cache.getSchemaForType(SchemaType.FLOW, false);

        // Then
        assertThat(notifications).hasValue(1);
    }

    private static CompletableFuture<Map<String, Object>> schemaOnNewThread(JsonSchemaCache cache) {
        return CompletableFuture.supplyAsync(() -> cache.getSchemaForType(SchemaType.FLOW, false), runnable -> Thread.ofPlatform().start(runnable));
    }

    private static void awaitGenerations(JsonSchemaGenerator generator, int count) {
        await().atMost(Duration.ofSeconds(10))
            .untilAsserted(() -> verify(generator, times(count)).schemas(any(), anyBoolean()));
    }

    private static Map<String, Object> blockOn(CountDownLatch latch, String version) throws InterruptedException {
        assertThat(latch.await(30, TimeUnit.SECONDS)).isTrue();
        return Map.of("version", version);
    }
}
