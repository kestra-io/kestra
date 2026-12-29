package io.kestra.core.runners;

import io.kestra.core.models.Plugin;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;

public interface Traces {
    /**
     * Get access to the OpenTelemetry.
     *
     * @see #getTracer()
     */
    OpenTelemetry getOpenTelemetry();

    /**
     * Get access to the OpenTelemetry tracer. Plugin can use it to add spans to the current trace.
     *
     * @see #getOpenTelemetry()
     */
    Tracer getTracer();

    /**
     * Create and start a new span.
     * Don't forget to end the span, usually in a finally block to be sure it ends eventually.
     *
     * @see #startSpan(Class, String, Attributes)
     */
    Span startSpan(Class<? extends Plugin> pluginClass, String spanName);

    /**
     * Create and start a new span with additional attributes.
     * Don't forget to end the span, usually in a finally block to be sure it ends eventually.
     *
     * @see #startSpan(Class, String)
     */
    Span startSpan(Class<? extends Plugin> pluginClass, String spanName, Attributes additionalAttributes);
}
