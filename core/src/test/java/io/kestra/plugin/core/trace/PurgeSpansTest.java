package io.kestra.plugin.core.trace;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.kestra.core.context.TestRunContextFactory;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.executions.SpanEntry;
import io.kestra.core.models.property.Property;
import io.kestra.core.repositories.SpanRepositoryInterface;
import io.kestra.core.utils.IdUtils;

import io.micronaut.data.model.Pageable;
import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@KestraTest
class PurgeSpansTest {
    @Inject
    private TestRunContextFactory runContextFactory;

    @Inject
    private SpanRepositoryInterface spanRepository;

    @Test
    void shouldPurgeOnlySpansOfTheFlowWhenNamespaceAndFlowAreSet() throws Exception {
        // Given
        String namespace = "purge.span.ns";
        String flowId = "purge-span-flow";
        String executionId = IdUtils.create();
        String otherExecutionId = IdUtils.create();
        Instant old = Instant.now().minus(10, ChronoUnit.DAYS);
        spanRepository.saveBatch(List.of(
            span(namespace, flowId, executionId, "0000000000000001", old),
            span(namespace, "other-flow", otherExecutionId, "0000000000000002", old)
        ));

        var purge = PurgeSpans.builder()
            .namespace(Property.ofValue(namespace))
            .flowId(Property.ofValue(flowId))
            .endDate(Property.ofValue(ZonedDateTime.now().minusDays(5).format(DateTimeFormatter.ISO_ZONED_DATE_TIME)))
            .build();

        // When
        var output = purge.run(runContextFactory.of(flowId, namespace));

        // Then
        assertThat(output.getCount()).isEqualTo(1);
        assertThat(spanRepository.findByExecutionId(MAIN_TENANT, executionId, Pageable.from(1, 10))).isEmpty();
        assertThat(spanRepository.findByExecutionId(MAIN_TENANT, otherExecutionId, Pageable.from(1, 10))).hasSize(1);
    }

    @Test
    void shouldThrowWhenFlowIdIsSetWithoutNamespace() {
        var purge = PurgeSpans.builder()
            .flowId(Property.ofValue("flow-without-ns"))
            .endDate(Property.ofValue(ZonedDateTime.now().format(DateTimeFormatter.ISO_ZONED_DATE_TIME)))
            .build();

        var runContext = runContextFactory.of("flow-without-ns", "any.ns");

        assertThatThrownBy(() -> purge.run(runContext))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Property `namespace` is required when `flowId` is set.");
    }

    private static SpanEntry span(String namespace, String flowId, String executionId, String spanId, Instant start) {
        return SpanEntry.builder()
            .tenantId(MAIN_TENANT)
            .namespace(namespace)
            .flowId(flowId)
            .executionId(executionId)
            .traceId(UUID.randomUUID().toString().replace("-", ""))
            .spanId(spanId)
            .name("span " + spanId)
            .startDate(start)
            .build();
    }
}
