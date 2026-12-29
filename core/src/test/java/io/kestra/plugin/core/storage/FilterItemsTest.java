package io.kestra.plugin.core.storage;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.serializers.FileSerde;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.storages.StorageInterface;

import jakarta.inject.Inject;

@KestraTest
class FilterItemsTest {
    private static final List<KeyValue> TEST_VALID_ITEMS = List.of(
        new KeyValue("k1", 1),
        new KeyValue("k2", 2),
        new KeyValue("k3", 3),
        new KeyValue("k4", 4)
    );

    private static final List<KeyValue> TEST_INVALID_ITEMS = List.of(
        new KeyValue("k1", 1),
        new KeyValue("k2", "dummy"),
        new KeyValue("k3", 3),
        new KeyValue("k4", 4)
    );

    @Inject
    RunContextFactory runContextFactory;

    @Inject
    StorageInterface storageInterface;

    @Test
    void shouldFilterGivenValidBooleanExpressionForInclude() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        FilterItems task = FilterItems
            .builder()
            .from(Property.ofValue(generateKeyValueFile(TEST_VALID_ITEMS, runContext).toString()))
            .filterCondition(" {{ value % 2 == 0 }} ")
            .filterType(Property.ofValue(FilterItems.FilterType.INCLUDE))
            .build();

        // When
        FilterItems.Output output = task.run(runContext);

        // Then
        Assertions.assertNotNull(output);
        Assertions.assertNotNull(output.getUri());
        Assertions.assertEquals(2, output.getDroppedItemsTotal());
        Assertions.assertEquals(4, output.getProcessedItemsTotal());
        assertFile(runContext, output, List.of(new KeyValue("k2", 2), new KeyValue("k4", 4)), KeyValue.class);
    }

    @Test
    void shouldFilterGivenValidBooleanExpressionForExclude() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        FilterItems task = FilterItems
            .builder()
            .from(Property.ofValue(generateKeyValueFile(TEST_VALID_ITEMS, runContext).toString()))
            .filterCondition(" {{ value % 2 == 0 }} ")
            .filterType(Property.ofValue(FilterItems.FilterType.EXCLUDE))
            .build();

        // When
        FilterItems.Output output = task.run(runContext);

        // Then
        Assertions.assertNotNull(output);
        Assertions.assertNotNull(output.getUri());
        Assertions.assertEquals(2, output.getDroppedItemsTotal());
        Assertions.assertEquals(4, output.getProcessedItemsTotal());
        assertFile(runContext, output, List.of(new KeyValue("k1", 1), new KeyValue("k3", 3)), KeyValue.class);
    }

    @Test
    void shouldThrowExceptionGivenInvalidRecordsForFail() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        FilterItems task = FilterItems
            .builder()
            .from(Property.ofValue(generateKeyValueFile(TEST_INVALID_ITEMS, runContext).toString()))
            .filterCondition(" {{ value % 2 == 0 }}")
            .filterType(Property.ofValue(FilterItems.FilterType.INCLUDE))
            .errorOrNullBehavior(Property.ofValue(FilterItems.ErrorOrNullBehavior.FAIL))
            .build();

        // When/Then
        Assertions.assertThrows(IllegalVariableEvaluationException.class, () -> task.run(runContext));
    }

    @Test
    void shouldFilterGivenInvalidRecordsForInclude() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        FilterItems task = FilterItems
            .builder()
            .from(Property.ofValue(generateKeyValueFile(TEST_INVALID_ITEMS, runContext).toString()))
            .filterCondition(" {{ value % 2 == 0 }}")
            .filterType(Property.ofValue(FilterItems.FilterType.INCLUDE))
            .errorOrNullBehavior(Property.ofValue(FilterItems.ErrorOrNullBehavior.INCLUDE))
            .build();

        // When
        FilterItems.Output output = task.run(runContext);

        // Then
        Assertions.assertNotNull(output);
        Assertions.assertNotNull(output.getUri());
        Assertions.assertEquals(2, output.getDroppedItemsTotal());
        Assertions.assertEquals(4, output.getProcessedItemsTotal());
        assertFile(runContext, output, List.of(new KeyValue("k2", "dummy"), new KeyValue("k4", 4)), KeyValue.class);
    }

    @Test
    void shouldFilterGivenInvalidRecordsForExclude() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        FilterItems task = FilterItems
            .builder()
            .from(Property.ofValue(generateKeyValueFile(TEST_INVALID_ITEMS, runContext).toString()))
            .filterCondition(" {{ value % 2 == 0 }}")
            .filterType(Property.ofValue(FilterItems.FilterType.INCLUDE))
            .errorOrNullBehavior(Property.ofValue(FilterItems.ErrorOrNullBehavior.EXCLUDE))
            .build();

        // When
        FilterItems.Output output = task.run(runContext);

        // Then
        Assertions.assertNotNull(output);
        Assertions.assertNotNull(output.getUri());
        Assertions.assertEquals(3, output.getDroppedItemsTotal());
        Assertions.assertEquals(4, output.getProcessedItemsTotal());
        assertFile(runContext, output, List.of(new KeyValue("k4", 4)), KeyValue.class);
    }

    @Test
    void shouldFilterWithNotMatchGivenNonBooleanValue() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        FilterItems task = FilterItems
            .builder()
            .from(Property.ofValue(generateKeyValueFile(TEST_VALID_ITEMS, runContext).toString()))
            .filterCondition("{{ value }}")
            .filterType(Property.ofValue(FilterItems.FilterType.INCLUDE))
            .errorOrNullBehavior(Property.ofValue(FilterItems.ErrorOrNullBehavior.FAIL))
            .build();

        // When
        FilterItems.Output output = task.run(runContext);

        // Then
        Assertions.assertNotNull(output);
        Assertions.assertNotNull(output.getUri());
        Assertions.assertEquals(0, output.getDroppedItemsTotal());
        Assertions.assertEquals(4, output.getProcessedItemsTotal());
        assertFile(runContext, output, TEST_VALID_ITEMS, KeyValue.class);
    }

    private static <T> void assertFile(final RunContext runContext,
        final FilterItems.Output output,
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
    void shouldFilterBinaryIonGivenValidBooleanExpressionForInclude() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        FilterItems task = FilterItems
            .builder()
            .from(Property.ofValue(generateBinaryKeyValueFile(TEST_VALID_ITEMS, runContext).toString()))
            .filterCondition(" {{ value % 2 == 0 }} ")
            .filterType(Property.ofValue(FilterItems.FilterType.INCLUDE))
            .build();

        // When
        FilterItems.Output output = task.run(runContext);

        // Then
        Assertions.assertNotNull(output);
        Assertions.assertNotNull(output.getUri());
        Assertions.assertEquals(2, output.getDroppedItemsTotal());
        Assertions.assertEquals(4, output.getProcessedItemsTotal());
        assertFile(runContext, output, List.of(new KeyValue("k2", 2), new KeyValue("k4", 4)), KeyValue.class);
    }

    @Test
    void shouldFilterBinaryIonGivenValidBooleanExpressionForExclude() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        FilterItems task = FilterItems
            .builder()
            .from(Property.ofValue(generateBinaryKeyValueFile(TEST_VALID_ITEMS, runContext).toString()))
            .filterCondition(" {{ value % 2 == 0 }} ")
            .filterType(Property.ofValue(FilterItems.FilterType.EXCLUDE))
            .build();

        // When
        FilterItems.Output output = task.run(runContext);

        // Then
        Assertions.assertNotNull(output);
        Assertions.assertNotNull(output.getUri());
        Assertions.assertEquals(2, output.getDroppedItemsTotal());
        Assertions.assertEquals(4, output.getProcessedItemsTotal());
        assertFile(runContext, output, List.of(new KeyValue("k1", 1), new KeyValue("k3", 3)), KeyValue.class);
    }

    @Test
    void shouldFilterGivenItemsWithDateAndTimeValues() throws Exception {
        // Given
        RunContext runContext = runContextFactory.of();

        FilterItems task = FilterItems
            .builder()
            .from(Property.ofValue(generateBinaryKeyValueFile(List.of(dateAndTimeItem(1), dateAndTimeItem(2)), runContext).toString()))
            .filterCondition("{{ id == 1 }}")
            .filterType(Property.ofValue(FilterItems.FilterType.INCLUDE))
            .build();

        // When
        FilterItems.Output output = task.run(runContext);

        // Then
        Assertions.assertEquals(1, output.getDroppedItemsTotal());
        Assertions.assertEquals(2, output.getProcessedItemsTotal());
        List<Object> ids = new ArrayList<>();
        try (InputStream resource = runContext.storage().getFile(output.getUri())) {
            FileSerde.read(resource, row -> ids.add(((Map<?, ?>) row).get("id")));
        }
        Assertions.assertEquals(List.of(1), ids);
    }

    @ParameterizedTest
    @ValueSource(strings = { "flow", "execution", "trigger" })
    void shouldNotReplaceTheExecutionContextWithTheFieldsOfARecord(String name) throws Exception {
        RunContext runContext = runContextFactory.of(Map.of("flow", Map.of("id", "own", "namespace", "io.kestra.tests"), "execution", Map.of("id", "own")));
        List<Map<String, Object>> records = List.of(Map.of(name, Map.of("id", "first")), Map.of(name, Map.of("id", "second")));

        FilterItems task = FilterItems
            .builder()
            .from(Property.ofValue(generateBinaryKeyValueFile(records, runContext).toString()))
            .filterCondition("{{ (" + name + ".id ?? 'none') == 'first' }}")
            .build();

        Assertions.assertEquals(2, task.run(runContext).getDroppedItemsTotal());
    }

    private static Map<String, Object> dateAndTimeItem(int id) {
        return Map.of(
            "id", id,
            "instant", Instant.parse("2026-10-15T10:00:00Z"),
            "localDate", LocalDate.of(2026, 10, 15),
            "localDateTime", LocalDateTime.of(2026, 10, 15, 10, 0),
            "zonedDateTime", ZonedDateTime.of(2026, 10, 15, 10, 0, 0, 0, ZoneId.of("Europe/Paris")),
            "offsetDateTime", OffsetDateTime.of(2026, 10, 15, 10, 0, 0, 0, ZoneOffset.ofHours(2)),
            "localTime", LocalTime.of(10, 0),
            "offsetTime", OffsetTime.of(10, 0, 0, 0, ZoneOffset.ofHours(2))
        );
    }

    record KeyValue(String key, Object value) {
    }
}