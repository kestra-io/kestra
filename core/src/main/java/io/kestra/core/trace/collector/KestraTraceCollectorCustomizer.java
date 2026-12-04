package io.kestra.core.trace.collector;

import java.util.concurrent.CompletableFuture;

import io.kestra.core.models.executions.SpanEntry;
import io.kestra.core.queues.DispatchQueueInterface;

import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.tracing.opentelemetry.OpenTelemetryBuilderCustomizer;
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdkBuilder;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Adds the Kestra span collector next to the exporter configured with {@code otel.traces.exporter},
 * so that traces can be sent both to Kestra and to an external backend like Jaeger.
 */
@Singleton
@Requires(property = "kestra.traces.collector.enabled", value = "true")
public class KestraTraceCollectorCustomizer implements OpenTelemetryBuilderCustomizer {
    private final BeanProvider<DispatchQueueInterface<SpanEntry>> spanQueue;
    private final boolean httpSpans;

    @Inject
    public KestraTraceCollectorCustomizer(
        BeanProvider<DispatchQueueInterface<SpanEntry>> spanQueue,
        @Property(name = "kestra.traces.collector.http.enabled", defaultValue = "false") boolean httpSpans) {
        this.spanQueue = spanQueue;
        this.httpSpans = httpSpans;
    }

    @Override
    public void configure(AutoConfiguredOpenTelemetrySdkBuilder builder) {
        var exporter = new KestraSpanExporter(httpSpans, spans -> spanQueue.isPresent() ? spanQueue.get().emitAsync(spans) : CompletableFuture.completedFuture(null));
        builder.addTracerProviderCustomizer((tracerProvider, config) -> tracerProvider.addSpanProcessor(BatchSpanProcessor.builder(exporter).build()));
    }
}
