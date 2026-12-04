package io.kestra.webserver.otel;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.junit.annotations.LoadFlowsWithTenant;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.SpanEntry;
import io.kestra.core.models.flows.State;
import io.kestra.core.repositories.SpanRepositoryInterface;
import io.kestra.core.tenant.TenantService;
import io.kestra.webserver.tenants.TenantValidationFilter;

import io.micronaut.data.model.Pageable;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.reactor.http.client.ReactorHttpClient;
import io.micronaut.test.annotation.MockBean;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@KestraTest(startRunner = true, environments = { "test", "otel-collector" })
class TraceCollectorTest {
    @Inject
    @Client("/")
    private ReactorHttpClient client;

    @Inject
    private SpanRepositoryInterface spanRepository;

    @Inject
    private TenantService tenantService;

    @MockBean(TenantService.class)
    public TenantService getTenantService() {
        return mock(TenantService.class);
    }

    @MockBean(TenantValidationFilter.class)
    public TenantValidationFilter getTenantValidationFilter() {
        return mock(TenantValidationFilter.class);
    }

    @Test
    @LoadFlowsWithTenant({ "flows/traces.yaml" })
    void shouldStoreSpansInDatabaseButNotHttpSpansWhenCollectorIsEnabled(String tenantId) {
        // Given
        when(tenantService.resolveTenant()).thenReturn(tenantId);

        // When
        Execution result = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/%s/executions/io.kestra.tests/trace-parent?wait=true".formatted(tenantId), null)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Execution.class
        );
        assertThat(result.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        // Then, spans are batched, queued then indexed asynchronously
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
        {
            List<SpanEntry> spans = spanRepository.findByExecutionId(tenantId, result.getId(), Pageable.from(1, 100));
            assertThat(spans)
                .extracting(SpanEntry::getName)
                .contains("EXECUTOR - %s_io.kestra.tests_trace-parent".formatted(tenantId), "WORKER - io.kestra.plugin.core.output.OutputValues");
            assertThat(spans).extracting(SpanEntry::getName).noneMatch(name -> name.startsWith("POST") || name.startsWith("GET"));
            assertThat(spans).allSatisfy(span ->
            {
                assertThat(span.getTraceId()).hasSize(32);
                assertThat(span.getEndDate()).isNotNull();
            });
        });
    }
}
