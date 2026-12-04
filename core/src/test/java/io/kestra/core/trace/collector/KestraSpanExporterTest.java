package io.kestra.core.trace.collector;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import io.kestra.core.models.executions.SpanEntry;
import io.kestra.core.trace.TraceUtils;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class KestraSpanExporterTest {
    private static final Attributes TENANT = Attributes.of(TraceUtils.ATTR_TENANT_ID, "tenant");

    private final List<SpanEntry> emitted = new ArrayList<>();

    @Test
    void shouldMapSpanToEntryWhenExported() {
        // Given
        KestraSpanExporter exporter = exporter(false);

        try (SdkTracerProvider tracerProvider = tracerProvider(exporter)) {
            var tracer = tracerProvider.get("test");

            // When
            Span parent = tracer.spanBuilder("parent")
                .setAllAttributes(Attributes.builder()
                    .put(TraceUtils.ATTR_TENANT_ID, "tenant")
                    .put(TraceUtils.ATTR_NAMESPACE, "io.kestra.tests")
                    .put(TraceUtils.ATTR_EXECUTION_ID, "execution")
                    .build())
                .startSpan();
            Span child = tracer.spanBuilder("child").setAllAttributes(TENANT).setParent(Context.current().with(parent)).startSpan();
            child.setStatus(StatusCode.ERROR, "failed");
            child.addEvent("exception");
            child.end();
            parent.end();

            // Then
            assertThat(emitted).hasSize(2);
            SpanEntry childEntry = emitted.get(0);
            SpanEntry parentEntry = emitted.get(1);

            assertThat(parentEntry.getTenantId()).isEqualTo("tenant");
            assertThat(parentEntry.getNamespace()).isEqualTo("io.kestra.tests");
            assertThat(parentEntry.getExecutionId()).isEqualTo("execution");
            assertThat(parentEntry.getParentSpanId()).isNull();

            assertThat(childEntry.getTraceId()).isEqualTo(parentEntry.getTraceId());
            assertThat(childEntry.getParentSpanId()).isEqualTo(parentEntry.getSpanId());
            assertThat(childEntry.getStatusCode()).isEqualTo("ERROR");
            assertThat(childEntry.getStatusMessage()).isEqualTo("failed");
            assertThat(childEntry.getEvents()).singleElement().extracting(SpanEntry.SpanEvent::name).isEqualTo("exception");
        }
    }

    @Test
    void shouldDropSpanWithoutTenant() {
        // When
        export(exporter(false), "test", Attributes.empty());

        // Then
        assertThat(emitted).isEmpty();
    }

    @Test
    void shouldDropHttpSpansWhenNotEnabled() {
        // When
        export(exporter(false), "io.micronaut.http.server", TENANT);
        export(exporter(false), "io.micronaut.http.client", TENANT);

        // Then
        assertThat(emitted).isEmpty();
    }

    @Test
    void shouldKeepHttpSpansWhenEnabled() {
        // When
        export(exporter(true), "io.micronaut.http.server", TENANT);

        // Then
        assertThat(emitted).hasSize(1);
    }

    @Test
    void shouldNotFailWhenSinkThrows() {
        // Given
        KestraSpanExporter exporter = new KestraSpanExporter(false, entries -> {
            throw new IllegalStateException("queue not ready");
        });

        // When, Then
        assertThatCode(() -> export(exporter, "test", TENANT)).doesNotThrowAnyException();
    }

    private KestraSpanExporter exporter(boolean httpSpans) {
        return new KestraSpanExporter(httpSpans, entries -> {
            emitted.addAll(entries);
            return CompletableFuture.completedFuture(null);
        });
    }

    private static SdkTracerProvider tracerProvider(KestraSpanExporter exporter) {
        return SdkTracerProvider.builder()
            .addSpanProcessor(SimpleSpanProcessor.create(exporter))
            .build();
    }

    private static void export(KestraSpanExporter exporter, String instrumentationScope, Attributes attributes) {
        try (SdkTracerProvider tracerProvider = tracerProvider(exporter)) {
            tracerProvider.get(instrumentationScope).spanBuilder("span").setAllAttributes(attributes).startSpan().end();
        }
    }
}
