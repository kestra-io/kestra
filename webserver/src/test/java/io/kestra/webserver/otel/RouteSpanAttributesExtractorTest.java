package io.kestra.webserver.otel;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.trace.TraceUtils;
import io.kestra.plugin.core.trigger.WebhookResponse;

import io.micronaut.http.HttpAttributes;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.uri.UriMatchTemplate;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.context.Context;

import static org.assertj.core.api.Assertions.assertThat;

class RouteSpanAttributesExtractorTest {
    private final RouteSpanAttributesExtractor extractor = new RouteSpanAttributesExtractor();

    @Test
    void shouldAddTenantNamespaceAndFlowIdWhenRouteHasThem() {
        // When
        Attributes attributes = extract("/api/v1/{tenant}/triggers/{namespace}/{flowId}/{triggerId}", "/api/v1/main/triggers/company.team/my-flow/my-trigger", HttpStatus.OK);

        // Then
        assertThat(attributes.get(TraceUtils.ATTR_TENANT_ID)).isEqualTo("main");
        assertThat(attributes.get(TraceUtils.ATTR_NAMESPACE)).isEqualTo("company.team");
        assertThat(attributes.get(TraceUtils.ATTR_FLOW_ID)).isEqualTo("my-flow");
    }

    @Test
    void shouldExposeIdUnderItsOwnAttributeWithoutUsingItAsFlowIdWhenRouteHasOnlyAnId() {
        // When
        Attributes attributes = extract("/api/v1/{tenant}/namespaces/{namespace}/policies/{id}", "/api/v1/main/namespaces/company.team/policies/my-policy", HttpStatus.OK);

        // Then
        assertThat(attributes.get(TraceUtils.ATTR_NAMESPACE)).isEqualTo("company.team");
        assertThat(attributes.get(TraceUtils.ATTR_ID)).isEqualTo("my-policy");
        assertThat(attributes.get(TraceUtils.ATTR_FLOW_ID)).isNull();
    }

    @Test
    void shouldAddExecutionIdAndTaskRunIdWhenRouteHasThem() {
        // When
        Attributes attributes = extract("/api/v1/{tenant}/executions/{executionId}/actions/eval/{taskRunId}", "/api/v1/main/executions/my-execution/actions/eval/my-taskrun", HttpStatus.OK);

        // Then
        assertThat(attributes.get(TraceUtils.ATTR_EXECUTION_ID)).isEqualTo("my-execution");
        assertThat(attributes.get(TraceUtils.ATTR_TASK_RUN_ID)).isEqualTo("my-taskrun");
    }

    @Test
    void shouldAddIdOfReturnedExecutionWhenRouteCreatesIt() {
        // Given
        MutableHttpRequest<Object> request = routedRequest("/api/v1/{tenant}/executions/{namespace}/{id}", "/api/v1/main/executions/company.team/my-flow");
        AttributesBuilder builder = Attributes.builder();

        // When
        extractor.onEnd(builder, Context.root(), request, HttpResponse.ok(Execution.builder().id("created-execution").build()), null);

        // Then
        assertThat(builder.build().get(TraceUtils.ATTR_EXECUTION_ID)).isEqualTo("created-execution");
    }

    @Test
    void shouldAddIdOfWebhookResponseWhenRouteCreatesExecution() {
        // Given
        MutableHttpRequest<Object> request = routedRequest("/api/v1/{tenant}/executions/webhook/{namespace}/{id}/{key}", "/api/v1/main/executions/webhook/company.team/my-flow/secret");
        AttributesBuilder builder = Attributes.builder();

        // When
        extractor.onEnd(builder, Context.root(), request, HttpResponse.ok(new WebhookResponse("main", "created-execution", "company.team", "my-flow", 1, null, null, null, null, null)), null);

        // Then
        assertThat(builder.build().get(TraceUtils.ATTR_EXECUTION_ID)).isEqualTo("created-execution");
    }

    @Test
    void shouldAddNothingWhenRouteHasNoVariable() {
        // When
        Attributes attributes = extract("/api/v1/configs", "/api/v1/configs", HttpStatus.OK);

        // Then
        assertThat(attributes.isEmpty()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(ints = { 401, 403, 404 })
    void shouldAddNothingWhenRequestIsRejected(int status) {
        // When, the tenant and the execution of the path are not proven to be the caller's
        Attributes attributes = extract("/api/v1/{tenant}/executions/{executionId}", "/api/v1/victim/executions/victim-execution", HttpStatus.valueOf(status));

        // Then
        assertThat(attributes.isEmpty()).isTrue();
    }

    @Test
    void shouldAddNothingWhenRequestFailedWithoutResponse() {
        // Given
        MutableHttpRequest<Object> request = routedRequest("/api/v1/{tenant}/executions/{executionId}", "/api/v1/main/executions/my-execution");
        AttributesBuilder builder = Attributes.builder();

        // When
        extractor.onEnd(builder, Context.root(), request, null, new IllegalStateException("failed"));

        // Then
        assertThat(builder.build().isEmpty()).isTrue();
    }

    @Test
    void shouldAddRouteAttributesOnlyWhenRequestEnds() {
        // Given
        MutableHttpRequest<Object> request = routedRequest("/api/v1/{tenant}/triggers/{namespace}/{flowId}/{triggerId}", "/api/v1/main/triggers/company.team/my-flow/my-trigger");
        AttributesBuilder builder = Attributes.builder();

        // When
        extractor.onStart(builder, Context.root(), request);

        // Then
        assertThat(builder.build().isEmpty()).isTrue();

        // When
        extractor.onEnd(builder, Context.root(), request, HttpResponse.ok(), null);

        // Then
        assertThat(builder.build().get(TraceUtils.ATTR_FLOW_ID)).isEqualTo("my-flow");
    }

    private Attributes extract(String uriTemplate, String path, HttpStatus status) {
        MutableHttpRequest<Object> request = routedRequest(uriTemplate, path);
        AttributesBuilder builder = Attributes.builder();

        extractor.onEnd(builder, Context.root(), request, HttpResponse.status(status), null);

        return builder.build();
    }

    private static MutableHttpRequest<Object> routedRequest(String uriTemplate, String path) {
        MutableHttpRequest<Object> request = HttpRequest.GET(path);
        request.setAttribute(HttpAttributes.ROUTE_MATCH, UriMatchTemplate.of(uriTemplate).match(path).orElseThrow());
        return request;
    }
}
