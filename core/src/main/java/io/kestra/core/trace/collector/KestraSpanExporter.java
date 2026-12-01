package io.kestra.core.trace.collector;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

import io.kestra.core.models.executions.SpanEntry;
import io.kestra.core.trace.TraceUtils;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import lombok.extern.slf4j.Slf4j;

/**
 * Stores the spans in the Kestra database by emitting them as {@link SpanEntry}.
 * <p>
 * Export is best-effort: a failure is logged and the batch is dropped, so tracing never impacts an execution.
 */
@Slf4j
public class KestraSpanExporter implements SpanExporter {
    private static final AttributeKey<String> SERVICE_NAME = AttributeKey.stringKey("service.name");

    private static final String HTTP_INSTRUMENTATION_PREFIX = "io.micronaut.http.";

    private final boolean httpSpans;
    private final Function<List<SpanEntry>, CompletionStage<Void>> sink;

    /**
     * @param httpSpans whether the spans of the HTTP server and client are stored, they can be numerous
     * @param sink where the spans are sent, it is called from the export thread and must resolve its queue lazily
     *             as the OpenTelemetry bean is built before the queue beans
     */
    public KestraSpanExporter(boolean httpSpans, Function<List<SpanEntry>, CompletionStage<Void>> sink) {
        this.httpSpans = httpSpans;
        this.sink = sink;
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        try {
            List<SpanEntry> entries = spans.stream().filter(this::shouldStore).map(KestraSpanExporter::toEntry).toList();
            if (!entries.isEmpty()) {
                sink.apply(entries).whenComplete((result, error) ->
                {
                    if (error != null) {
                        log.warn("Unable to store {} span(s), they are dropped.", entries.size(), error);
                    }
                });
            }
        } catch (Exception e) {
            log.warn("Unable to store {} span(s), they are dropped.", spans.size(), e);
        }
        return CompletableResultCode.ofSuccess();
    }

    @Override
    public CompletableResultCode flush() {
        return CompletableResultCode.ofSuccess();
    }

    @Override
    public CompletableResultCode shutdown() {
        return CompletableResultCode.ofSuccess();
    }

    // A span without tenant could neither be read nor purged.
    private boolean shouldStore(SpanData span) {
        return span.getAttributes().get(TraceUtils.ATTR_TENANT_ID) != null
            && (httpSpans || !span.getInstrumentationScopeInfo().getName().startsWith(HTTP_INSTRUMENTATION_PREFIX));
    }

    static SpanEntry toEntry(SpanData span) {
        Attributes attributes = span.getAttributes();
        SpanContext parent = span.getParentSpanContext();

        return SpanEntry.builder()
            .tenantId(attributes.get(TraceUtils.ATTR_TENANT_ID))
            .namespace(attributes.get(TraceUtils.ATTR_NAMESPACE))
            .flowId(attributes.get(TraceUtils.ATTR_FLOW_ID))
            .executionId(attributes.get(TraceUtils.ATTR_EXECUTION_ID))
            .taskId(attributes.get(TraceUtils.ATTR_TASK_ID))
            .traceId(span.getTraceId())
            .spanId(span.getSpanId())
            .parentSpanId(parent.isValid() ? parent.getSpanId() : null)
            .name(span.getName())
            .kind(span.getKind().name())
            .startDate(toInstant(span.getStartEpochNanos()))
            .endDate(span.hasEnded() ? toInstant(span.getEndEpochNanos()) : null)
            .statusCode(span.getStatus().getStatusCode().name())
            .statusMessage(span.getStatus().getDescription().isEmpty() ? null : span.getStatus().getDescription())
            .serviceName(span.getResource().getAttribute(SERVICE_NAME))
            .attributes(toMap(attributes))
            .events(span.getEvents().isEmpty() ? null : span.getEvents().stream().map(KestraSpanExporter::toEvent).toList())
            .build();
    }

    private static SpanEntry.SpanEvent toEvent(EventData event) {
        return new SpanEntry.SpanEvent(event.getName(), toInstant(event.getEpochNanos()), toMap(event.getAttributes()));
    }

    private static Map<String, Object> toMap(Attributes attributes) {
        if (attributes.isEmpty()) {
            return null;
        }
        Map<String, Object> map = HashMap.newHashMap(attributes.size());
        attributes.forEach((key, value) -> map.put(key.getKey(), value));
        return map;
    }

    private static Instant toInstant(long epochNanos) {
        return Instant.ofEpochSecond(epochNanos / 1_000_000_000L, epochNanos % 1_000_000_000L);
    }
}
