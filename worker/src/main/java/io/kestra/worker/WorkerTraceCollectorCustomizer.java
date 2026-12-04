package io.kestra.worker;

import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import com.google.common.base.Suppliers;

import io.kestra.core.models.executions.SpanEntry;
import io.kestra.core.trace.collector.KestraSpanExporter;
import io.kestra.core.trace.collector.KestraTraceCollectorCustomizer;
import io.kestra.worker.queues.WorkerQueue;
import io.kestra.worker.queues.WorkerQueueRegistry;

import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import io.micronaut.tracing.opentelemetry.OpenTelemetryBuilderCustomizer;
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdkBuilder;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import jakarta.inject.Singleton;

/**
 * Sends the spans collected by Kestra to the intra worker queue {@link WorkerQueue}, as a worker has no access to the span queue.
 */
@Singleton
@Requires(property = "kestra.traces.collector.enabled", value = "true")
@Requires(property = "kestra.server-type", value = "WORKER")
@Replaces(KestraTraceCollectorCustomizer.class)
public class WorkerTraceCollectorCustomizer implements OpenTelemetryBuilderCustomizer {
    private final Supplier<WorkerQueue<SpanEntry>> workerSpanQueue;
    private final boolean httpSpans;

    public WorkerTraceCollectorCustomizer(
        WorkerQueueRegistry workerQueueRegistry,
        @Property(name = "kestra.traces.collector.http.enabled", defaultValue = "false") boolean httpSpans) {
        this.httpSpans = httpSpans;
        // The queue is created during the worker initialization, so its retrieval must be delayed until it's available.
        this.workerSpanQueue = Suppliers.memoize(() -> workerQueueRegistry.get(SpanEntry.class));
    }

    @Override
    public void configure(AutoConfiguredOpenTelemetrySdkBuilder builder) {
        var exporter = new KestraSpanExporter(httpSpans, spans -> {
            WorkerQueue<SpanEntry> queue;
            try {
                queue = workerSpanQueue.get();
            } catch (IllegalStateException e) {
                // Spans exported before the worker is initialized are dropped, as tracing is best-effort.
                return CompletableFuture.completedFuture(null);
            }
            for (SpanEntry span : spans) {
                // Spans are best-effort and this thread is their only producer: drop them rather than block the export when the queue is full.
                if (queue.remainingCapacity() == 0) {
                    break;
                }
                queue.put(span);
            }
            return CompletableFuture.completedFuture(null);
        });
        builder.addTracerProviderCustomizer((tracerProvider, config) -> tracerProvider.addSpanProcessor(BatchSpanProcessor.builder(exporter).build()));
    }
}
