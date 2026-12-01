package io.kestra.webserver.controllers.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.executions.SpanEntry;
import io.kestra.core.repositories.SpanRepositoryInterface;
import io.kestra.core.utils.IdUtils;
import io.kestra.webserver.responses.PagedResults;

import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.reactor.http.client.ReactorHttpClient;
import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@KestraTest
class TraceControllerTest {
    @Inject
    @Client("/")
    ReactorHttpClient client;

    @Inject
    SpanRepositoryInterface spanRepository;

    @SuppressWarnings("unchecked")
    @Test
    void shouldReturnSpansOrderedByStartDateWhenSearchingByExecution() {
        // Given
        String executionId = IdUtils.create();
        String traceId = UUID.randomUUID().toString().replace("-", "");
        Instant now = Instant.now();
        spanRepository.saveBatch(List.of(
            span(traceId, executionId, "0000000000000002", now.plusMillis(10)),
            span(traceId, executionId, "0000000000000001", now)
        ));

        // When
        PagedResults<SpanEntry> spans = client.toBlocking().retrieve(
            HttpRequest.GET("/api/v1/main/traces/executions/" + executionId),
            Argument.of(PagedResults.class, SpanEntry.class)
        );

        // Then
        assertThat(spans.getTotal()).isEqualTo(2L);
        assertThat(spans.getResults()).extracting(SpanEntry::getSpanId).containsExactly("0000000000000001", "0000000000000002");
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldReturnSpansOfTheTraceOrderedByStartDateWhenGettingByTraceId() {
        // Given
        String traceId = UUID.randomUUID().toString().replace("-", "");
        Instant now = Instant.now();
        spanRepository.saveBatch(List.of(
            span(traceId, IdUtils.create(), "0000000000000002", now.plusMillis(10)),
            span(traceId, IdUtils.create(), "0000000000000001", now)
        ));

        // When
        PagedResults<SpanEntry> spans = client.toBlocking().retrieve(
            HttpRequest.GET("/api/v1/main/traces/" + traceId),
            Argument.of(PagedResults.class, SpanEntry.class)
        );

        // Then
        assertThat(spans.getTotal()).isEqualTo(2L);
        assertThat(spans.getResults()).extracting(SpanEntry::getSpanId).containsExactly("0000000000000001", "0000000000000002");
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldSearchSpansMostRecentFirstWhenFiltering() {
        // Given
        String executionId = IdUtils.create();
        Instant now = Instant.now();
        spanRepository.saveBatch(List.of(
            span(UUID.randomUUID().toString().replace("-", ""), executionId, "0000000000000001", now),
            span(UUID.randomUUID().toString().replace("-", ""), executionId, "0000000000000002", now.plusSeconds(10)),
            span(UUID.randomUUID().toString().replace("-", ""), IdUtils.create(), "0000000000000003", now.plusSeconds(20))
        ));

        // When
        PagedResults<SpanEntry> spans = client.toBlocking().retrieve(
            HttpRequest.GET("/api/v1/main/traces?filters[executionId][EQUALS]=" + executionId),
            Argument.of(PagedResults.class, SpanEntry.class)
        );

        // Then
        assertThat(spans.getTotal()).isEqualTo(2L);
        assertThat(spans.getResults()).extracting(SpanEntry::getSpanId).containsExactly("0000000000000002", "0000000000000001");
    }

    @Test
    void shouldRejectUnknownSortFieldWhenSearching() {
        assertThatThrownBy(() -> client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/traces?sort=nope:asc")))
            .isInstanceOfSatisfying(HttpClientResponseException.class, e -> assertThat(e.getStatus().getCode()).isBetween(400, 499));
    }

    @SuppressWarnings("unchecked")
    @Test
    void shouldReturnNoSpanWhenExecutionHasNone() {
        PagedResults<SpanEntry> spans = client.toBlocking().retrieve(
            HttpRequest.GET("/api/v1/main/traces/executions/" + IdUtils.create()),
            Argument.of(PagedResults.class, SpanEntry.class)
        );

        assertThat(spans.getTotal()).isZero();
    }

    private static SpanEntry span(String traceId, String executionId, String spanId, Instant start) {
        return SpanEntry.builder()
            .tenantId(MAIN_TENANT)
            .namespace("io.kestra.tests")
            .flowId("flow")
            .executionId(executionId)
            .traceId(traceId)
            .spanId(spanId)
            .name("span " + spanId)
            .startDate(start)
            .build();
    }
}
