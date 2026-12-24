package io.kestra.plugin.core.storage;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.storages.StorageInterface;

import jakarta.inject.Inject;

@KestraTest
class DeduplicateItemsTest {

    @Inject
    RunContextFactory runContextFactory;

    @Inject
    StorageInterface storageInterface;

    @Test
    void shouldDeduplicateFileGivenKeyExpression() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        List<KeyValue1> values = List.of(
            new KeyValue1("k1", "v1"),
            new KeyValue1("k2", "v1"),
            new KeyValue1("k3", "v1"),
            new KeyValue1("k1", "v2"),
            new KeyValue1("k2", "v2"),
            new KeyValue1("k2", null),
            new KeyValue1("k3", "v2"),
            new KeyValue1("k1", "v3")
        );

        DeduplicateItems task = DeduplicateItems
            .builder()
            .from(Property.ofValue(generateKeyValueFile(values, runContext).toString()))
            .expr(" {{ key }} ")
            .build();

        // When
        DeduplicateItems.Output output = task.run(runContext);

        // Then
        Assertions.assertNotNull(output);
        Assertions.assertNotNull(output.getUri());
        Assertions.assertEquals(3, output.getNumKeys());
        Assertions.assertEquals(5, output.getDroppedItemsTotal());
        Assertions.assertEquals(8, output.getProcessedItemsTotal());

        List<KeyValue1> expected = List.of(
            new KeyValue1("k2", null),
            new KeyValue1("k3", "v2"),
            new KeyValue1("k1", "v3")
        );
        assertSimpleCompactedFile(runContext, output, expected, KeyValue1.class);
    }

    @Test
    void shouldDeduplicateFileGivenKeyExpressionReturningArray() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        List<KeyValue2> values = List.of(
            new KeyValue2("k1", "k1", "v1"),
            new KeyValue2("k2", "k2", "v1"),
            new KeyValue2("k3", "k3", "v1"),
            new KeyValue2("k1", "k1", "v2"),
            new KeyValue2("k2", "k2", null),
            new KeyValue2("k3", "k3", "v2"),
            new KeyValue2("k1", "k1", "v3")
        );

        DeduplicateItems task = DeduplicateItems
            .builder()
            .from(Property.ofValue(generateKeyValueFile(values, runContext).toString()))
            .expr(" {{ key }}-{{ v1 }}")
            .build();

        // When
        DeduplicateItems.Output output = task.run(runContext);

        // Then
        Assertions.assertNotNull(output);
        Assertions.assertNotNull(output.getUri());
        Assertions.assertEquals(3, output.getNumKeys());
        Assertions.assertEquals(4, output.getDroppedItemsTotal());
        Assertions.assertEquals(7, output.getProcessedItemsTotal());

        List<KeyValue2> expected = List.of(
            new KeyValue2("k2", "k2", null),
            new KeyValue2("k3", "k3", "v2"),
            new KeyValue2("k1", "k1", "v3")
        );
        assertSimpleCompactedFile(runContext, output, expected, KeyValue2.class);
    }

    private static <T> void assertSimpleCompactedFile(final RunContext runContext,
        final DeduplicateItems.Output output,
        final List<T> expected,
        final Class<T> type) throws IOException {
        try (InputStream resource = new java.io.BufferedInputStream(runContext.storage().getFile(output.getUri()), io.kestra.core.serializers.FileSerde.BUFFER_SIZE)) {
            List<T> list = new java.util.ArrayList<>();
            io.kestra.core.serializers.FileSerde.read(resource, row -> list.add(JacksonMapper.ofIon().convertValue(row, type)));
            Assertions.assertEquals(expected, list);
        }
    }

    private URI generateKeyValueFile(final List<?> items, RunContext runContext) throws IOException {
        Path path = runContext.workingDir().createTempFile(".ion");
        try (final BufferedWriter writer = Files.newBufferedWriter(path)) {
            items.forEach(object ->
            {
                try {
                    writer.write(JacksonMapper.ofIon().writeValueAsString(object));
                    writer.newLine();
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            });
        }
        return runContext.storage().putFile(path.toFile());
    }

    private URI generateBinaryKeyValueFile(final List<?> items, RunContext runContext) throws IOException {
        Path path = runContext.workingDir().createTempFile(".ion");
        try (var output = new java.io.BufferedOutputStream(new java.io.FileOutputStream(path.toFile()), io.kestra.core.serializers.FileSerde.BUFFER_SIZE)) {
            for (Object item : items) {
                io.kestra.core.serializers.FileSerde.write(output, item);
            }
        }
        return runContext.storage().putFile(path.toFile());
    }

    @Test
    void shouldDeduplicateBinaryIonFileGivenKeyExpression() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        List<KeyValue1> values = List.of(
            new KeyValue1("k1", "v1"),
            new KeyValue1("k2", "v1"),
            new KeyValue1("k3", "v1"),
            new KeyValue1("k1", "v2"),
            new KeyValue1("k2", "v2"),
            new KeyValue1("k2", null),
            new KeyValue1("k3", "v2"),
            new KeyValue1("k1", "v3")
        );

        DeduplicateItems task = DeduplicateItems
            .builder()
            .from(Property.ofValue(generateBinaryKeyValueFile(values, runContext).toString()))
            .expr(" {{ key }} ")
            .build();

        // When
        DeduplicateItems.Output output = task.run(runContext);

        // Then
        Assertions.assertNotNull(output);
        Assertions.assertNotNull(output.getUri());
        Assertions.assertEquals(3, output.getNumKeys());
        Assertions.assertEquals(5, output.getDroppedItemsTotal());
        Assertions.assertEquals(8, output.getProcessedItemsTotal());

        List<KeyValue1> expected = List.of(
            new KeyValue1("k2", null),
            new KeyValue1("k3", "v2"),
            new KeyValue1("k1", "v3")
        );
        assertSimpleCompactedFile(runContext, output, expected, KeyValue1.class);
    }

    @ParameterizedTest
    @ValueSource(strings = { "flow", "execution", "trigger" })
    void shouldNotReplaceTheExecutionContextWithTheFieldsOfARecord(String name) throws Exception {
        RunContext runContext = runContextFactory.of(Map.of("flow", Map.of("id", "own", "namespace", "io.kestra.tests"), "execution", Map.of("id", "own")));
        List<Map<String, Object>> records = List.of(Map.of(name, Map.of("id", "first")), Map.of(name, Map.of("id", "second")));

        DeduplicateItems task = DeduplicateItems
            .builder()
            .from(Property.ofValue(generateBinaryKeyValueFile(records, runContext).toString()))
            .expr("{{ " + name + ".id ?? 'none' }}")
            .build();

        Assertions.assertEquals(1, task.run(runContext).getNumKeys());
    }

    record KeyValue1(String key, Object value) {
    }

    record KeyValue2(String key, Object v1, Object v2) {
    }
}