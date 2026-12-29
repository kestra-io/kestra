package io.kestra.core.trace.propagation;

import java.util.Optional;

import org.junit.jupiter.api.Test;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.ContextPropagators;

import static org.assertj.core.api.Assertions.assertThat;

class TracePropagationTest {
    @Test
    void shouldReturnEmptyWhenOpenTelemetryIsEmpty() {
        Optional<String> traceParent = TracePropagation.traceParent(Optional.empty(), Context.root());

        assertThat(traceParent).isEmpty();
    }

    @Test
    void shouldReturnEmptyWhenNoActiveSpanInContext() {
        OpenTelemetry openTelemetry = OpenTelemetry.propagating(
            ContextPropagators.create(W3CTraceContextPropagator.getInstance())
        );

        Optional<String> traceParent = TracePropagation.traceParent(Optional.of(openTelemetry), Context.root());

        assertThat(traceParent).isEmpty();
    }

    @Test
    void shouldExtractTraceParentFromContext() {
        OpenTelemetry openTelemetry = OpenTelemetry.propagating(
            ContextPropagators.create(W3CTraceContextPropagator.getInstance())
        );
        String traceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        String spanId = "00f067aa0ba902b7";
        SpanContext spanContext = SpanContext.create(
            traceId,
            spanId,
            TraceFlags.getSampled(),
            TraceState.getDefault()
        );
        Context context = Context.root().with(Span.wrap(spanContext));

        Optional<String> traceParent = TracePropagation.traceParent(Optional.of(openTelemetry), context);

        assertThat(traceParent).contains("00-" + traceId + "-" + spanId + "-01");
    }
}