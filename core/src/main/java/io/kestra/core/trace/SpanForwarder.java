package io.kestra.core.trace;

import io.kestra.core.models.tasks.runners.otlp.OtlpRecord;
import io.kestra.core.runners.RunContext;
import io.kestra.core.trace.propagation.RunContextTextMapGetter;
import io.kestra.core.utils.ListUtils;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.trace.*;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.slf4j.Logger;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Singleton
public class SpanForwarder {
    // Set to false as soon as the SDK ignores a forced id, so later spans do not point to ids that do not exist.
    private volatile boolean idsPreserved = true;

    @Inject
    private Optional<OpenTelemetry> openTelemetry;

    public void forward(List<OtlpRecord.ResourceSpans> resourceSpans, RunContext runContext) {
        if (openTelemetry.isEmpty() || resourceSpans == null || resourceSpans.isEmpty()) {
            return;
        }

        // Extract the Kestra RunContext's trace context to serve as the parent.
        var propagator = openTelemetry.get().getPropagators().getTextMapPropagator();
        Context taskRunContext = propagator.extract(Context.current(), runContext, RunContextTextMapGetter.INSTANCE);
        Attributes defaultAttributes = TraceUtils.attributesFrom(runContext);
        String taskRunTraceId = Span.fromContext(taskRunContext).getSpanContext().getTraceId();

        Map<String, Context> contextBySpanId = new HashMap<>();
        for (PendingSpan pending : parentsFirst(pendingSpans(resourceSpans))) {
            forwardSpan(pending, taskRunContext, taskRunTraceId, defaultAttributes, contextBySpanId, runContext);
        }
    }

    private List<PendingSpan> pendingSpans(List<OtlpRecord.ResourceSpans> resourceSpans) {
        List<PendingSpan> pending = new ArrayList<>();
        for (OtlpRecord.ResourceSpans resourceSpan : resourceSpans) {
            Attributes resourceAttributes = toAttributes(resourceSpan.resource() != null ? resourceSpan.resource().attributes() : null);

            for (OtlpRecord.ScopeSpans scopeSpan : ListUtils.emptyOnNull(resourceSpan.scopeSpans())) {
                String scopeName = scopeSpan.scope() != null && scopeSpan.scope().name() != null ? scopeSpan.scope().name() : "unknown";
                String scopeVersion = scopeSpan.scope() != null ? scopeSpan.scope().version() : null;
                Tracer scopeTracer = scopeVersion != null ? openTelemetry.get().getTracer(scopeName, scopeVersion) : openTelemetry.get().getTracer(scopeName);

                for (OtlpRecord.Span span : ListUtils.emptyOnNull(scopeSpan.spans())) {
                    pending.add(new PendingSpan(scopeTracer, resourceAttributes, span));
                }
            }
        }
        return pending;
    }

    // Exporters emit spans when they end, so children precede parents and parents must be forwarded first.
    // The chains are walked iteratively because their depth is controlled by the script.
    private List<PendingSpan> parentsFirst(List<PendingSpan> pending) {
        Map<String, PendingSpan> bySpanId = new HashMap<>();
        for (PendingSpan span : pending) {
            if (span.span().spanId() != null) {
                bySpanId.put(span.span().spanId(), span);
            }
        }

        List<PendingSpan> ordered = new ArrayList<>(pending.size());
        Set<PendingSpan> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (PendingSpan span : pending) {
            Deque<PendingSpan> chain = new ArrayDeque<>();
            PendingSpan current = span;
            while (current != null && visited.add(current)) {
                chain.push(current);
                String parentSpanId = current.span().parentSpanId();
                current = parentSpanId == null ? null : bySpanId.get(parentSpanId);
            }
            ordered.addAll(chain);
        }
        return ordered;
    }

    private void forwardSpan(PendingSpan pending, Context taskRunContext, String taskRunTraceId, Attributes defaultAttributes, Map<String, Context> contextBySpanId, RunContext runContext) {
        OtlpRecord.Span span = pending.span();
        try {
            boolean keepIds = idsPreserved && belongsToTaskRunTrace(span, taskRunTraceId);
            String workerSpanId = Span.fromContext(taskRunContext).getSpanContext().getSpanId();
            boolean keepOwnId = keepIds && isUnusedSpanId(span, workerSpanId, contextBySpanId);
            Context parentContext = determineParentContext(span, taskRunContext, taskRunTraceId, keepIds, contextBySpanId, runContext.logger());

            SpanBuilder spanBuilder = pending.tracer().spanBuilder(span.name() != null ? span.name() : "unknown")
                .setParent(parentContext);

            if (span.kind() != null) {
                spanBuilder.setSpanKind(mapSpanKind(span.kind()));
            }

            if (span.startTimeUnixNano() != null) {
                spanBuilder.setStartTimestamp(span.startTimeUnixNano(), TimeUnit.NANOSECONDS);
            }

            AttributesBuilder attributesBuilder = Attributes.builder().putAll(pending.resourceAttributes());
            if (span.attributes() != null) {
                attributesBuilder.putAll(toAttributes(span.attributes()));
            }
            // Applied last so a script cannot forge the tenant or execution attributes.
            attributesBuilder.putAll(defaultAttributes);
            spanBuilder.setAllAttributes(attributesBuilder.build());

            if (span.links() != null) {
                for (OtlpRecord.SpanLink link : span.links()) {
                    // We cannot easily map links since they rely on SpanContext which is constructed from traceId/spanId.
                    // It requires recreating SpanContext, but we can do that since SpanContext.create(...) takes strings.
                    if (link.traceId() != null && link.spanId() != null) {
                        io.opentelemetry.api.trace.SpanContext linkContext = io.opentelemetry.api.trace.SpanContext.create(
                            link.traceId(),
                            link.spanId(),
                            io.opentelemetry.api.trace.TraceFlags.getDefault(),
                            io.opentelemetry.api.trace.TraceState.getDefault()
                        );
                        spanBuilder.addLink(linkContext, toAttributes(link.attributes()));
                    }
                }
            }

            Span newSpan = keepOwnId ? KestraIdGenerator.withSpanId(span.spanId(), spanBuilder::startSpan) : spanBuilder.startSpan();
            if (keepOwnId && newSpan.getSpanContext().isValid() && !span.spanId().equals(newSpan.getSpanContext().getSpanId())) {
                idsPreserved = false;
                runContext.logger().warn("The OpenTelemetry SDK did not keep the span ids of the script, forwarded spans are attached to the task run when their parent is not forwarded yet.");
            }

            try (var _ = newSpan.makeCurrent()) {
                if (span.spanId() != null && !span.spanId().equals(workerSpanId)) {
                    contextBySpanId.putIfAbsent(span.spanId(), Context.current());
                }

                if (span.events() != null) {
                    for (OtlpRecord.SpanEvent event : span.events()) {
                        String eventName = event.name() != null ? event.name() : "unknown";
                        Attributes eventAttributes = toAttributes(event.attributes());
                        if (event.timeUnixNano() != null) {
                            newSpan.addEvent(eventName, eventAttributes, event.timeUnixNano(), TimeUnit.NANOSECONDS);
                        } else {
                            newSpan.addEvent(eventName, eventAttributes);
                        }
                    }
                }

                if (span.status() != null && span.status().code() != null) {
                    newSpan.setStatus(mapStatusCode(span.status().code()), span.status().message());
                }
            } finally {
                if (span.endTimeUnixNano() != null) {
                    newSpan.end(span.endTimeUnixNano(), TimeUnit.NANOSECONDS);
                } else {
                    newSpan.end();
                }
            }
        } catch (Exception e) {
            runContext.logger().warn("Failed to forward span '{}'", span.name(), e);
        }
    }

    private boolean belongsToTaskRunTrace(OtlpRecord.Span span, String taskRunTraceId) {
        return TraceId.isValid(taskRunTraceId)
            && taskRunTraceId.equals(span.traceId())
            && span.spanId() != null
            && SpanId.isValid(span.spanId());
    }

    // A script must not reuse the id of the worker span, of a span already forwarded, or its own parent id.
    private boolean isUnusedSpanId(OtlpRecord.Span span, String workerSpanId, Map<String, Context> contextBySpanId) {
        return !span.spanId().equals(workerSpanId)
            && !span.spanId().equals(span.parentSpanId())
            && !contextBySpanId.containsKey(span.spanId());
    }

    // A span of the task run trace is parented by ids, so a child forwarded before its parent still points to it.
    private Context determineParentContext(OtlpRecord.Span span, Context taskRunContext, String taskRunTraceId, boolean keepIds, Map<String, Context> contextBySpanId, Logger logger) {
        String parentSpanId = span.parentSpanId();
        if (parentSpanId == null || parentSpanId.isBlank()) {
            return taskRunContext;
        }

        Context parentContext = contextBySpanId.get(parentSpanId);
        if (parentContext != null) {
            return parentContext;
        }

        if (keepIds && SpanId.isValid(parentSpanId) && !parentSpanId.equals(span.spanId())) {
            SpanContext remoteParent = SpanContext.create(taskRunTraceId, parentSpanId, Span.fromContext(taskRunContext).getSpanContext().getTraceFlags(), TraceState.getDefault());
            return Context.root().with(Span.wrap(remoteParent));
        }

        logger.warn("Parent span id {} not found for span {}, attaching to task run context", parentSpanId, span.name());
        return taskRunContext;
    }

    private SpanKind mapSpanKind(int kind) {
        return switch (kind) {
            case 2 -> SpanKind.SERVER;
            case 3 -> SpanKind.CLIENT;
            case 4 -> SpanKind.PRODUCER;
            case 5 -> SpanKind.CONSUMER;
            default -> SpanKind.INTERNAL;
        };
    }

    private StatusCode mapStatusCode(int code) {
        return switch (code) {
            case 1 -> StatusCode.OK;
            case 2 -> StatusCode.ERROR;
            default -> StatusCode.UNSET;
        };
    }

    private Attributes toAttributes(List<OtlpRecord.KeyValue> keyValues) {
        if (keyValues == null || keyValues.isEmpty()) {
            return Attributes.empty();
        }
        AttributesBuilder builder = Attributes.builder();
        for (OtlpRecord.KeyValue kv : keyValues) {
            if (kv.key() != null && kv.value() != null) {
                String value = kv.value().asText();
                if (value != null) {
                    builder.put(kv.key(), value);
                }
            }
        }
        return builder.build();
    }

    private record PendingSpan(Tracer tracer, Attributes resourceAttributes, OtlpRecord.Span span) {
    }
}
