package io.kestra.core.docs;

import java.util.Map;

import io.kestra.core.plugins.PluginRegistry;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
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
    void shouldDropStubSchemasAndDefinitionsWhenPluginRegistryChanges() {
        // Given
        JsonSchemaGenerator generator = mock(JsonSchemaGenerator.class);
        PluginRegistry registry = mock(PluginRegistry.class);
        when(generator.schemasWithStubs(any(), anyBoolean(), any())).thenReturn(Map.of("version", "1"), Map.of("version", "2"));
        when(generator.definitionsOf("a.Task")).thenReturn(Map.of("version", "1"), Map.of("version", "2"));
        when(registry.hash()).thenReturn(1L);
        JsonSchemaCache cache = new JsonSchemaCache(generator, registry);
        cache.getStubSchemaForType(SchemaType.FLOW, false);
        cache.getDefinitionsOf("a.Task");
        assertThat(cache.getDefinitionsOf("a.Task")).containsEntry("version", "1");

        // When
        when(registry.hash()).thenReturn(2L);

        // Then
        assertThat(cache.getStubSchemaForType(SchemaType.FLOW, false)).containsEntry("version", "2");
        assertThat(cache.getDefinitionsOf("a.Task")).containsEntry("version", "2");
    }

    @Test
    void shouldKeepTheDefinitionsCacheWithinItsLimit() {
        // Given
        JsonSchemaGenerator generator = mock(JsonSchemaGenerator.class);
        when(generator.definitionsOf(any())).thenReturn(Map.of("description", "x".repeat(1_000_000)));
        JsonSchemaCache cache = new JsonSchemaCache(generator, mock(PluginRegistry.class));

        // When
        for (int i = 0; i < 20; i++) {
            cache.getDefinitionsOf("a.Task" + i);
        }

        // Then
        assertThat(cache.definitionsSize()).isPositive().isLessThanOrEqualTo(JsonSchemaCache.MAX_DEFINITIONS_SIZE);
    }
}
