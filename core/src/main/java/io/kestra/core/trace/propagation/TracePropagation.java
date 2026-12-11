package io.kestra.core.trace.propagation;

import java.util.Optional;

import io.kestra.core.trace.TraceUtils;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;

public final class TracePropagation {
    private TracePropagation() {
    }

    public static Optional<String> traceParent(Optional<OpenTelemetry> openTelemetry, Context context) {
        return openTelemetry.map(ignored -> TraceUtils.traceParent(Span.fromContext(context).getSpanContext()));
    }
}
