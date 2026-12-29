package io.kestra.core.runners;

import io.kestra.core.models.Plugin;
import io.kestra.core.trace.TraceUtils;
import io.micronaut.context.ApplicationContext;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import jakarta.inject.Singleton;

@Singleton
public class RunContextTracesFactory {
    public Traces create(ApplicationContext applicationContext, RunContext runContext) {
        var openTelemetry = applicationContext.findBean(OpenTelemetry.class).orElseGet(() -> OpenTelemetry.noop());
        var tracer = applicationContext.findBean(Tracer.class).orElseGet(() -> openTelemetry.getTracer("noop"));
        return new TracesImpl(openTelemetry, tracer, runContext);
    }

    static class TracesImpl implements Traces {
        private final OpenTelemetry openTelemetry;
        private final Tracer tracer;
        private final RunContext runContext;

        TracesImpl(OpenTelemetry openTelemetry, Tracer tracer, RunContext runContext) {
            this.openTelemetry = openTelemetry;
            this.tracer = tracer;
            this.runContext = runContext;
        }

        @Override
        public OpenTelemetry getOpenTelemetry() {
            return openTelemetry;
        }

        @Override
        public Tracer getTracer() {
            return tracer;
        }

        @Override
        public Span startSpan(Class<? extends Plugin> pluginClass, String spanName) {
            var finalSpanName = "WORKER - " + pluginClass.getName() + " - " + spanName;
            var defaultAttributes = TraceUtils.attributesFrom(runContext);
            var spanBuilder = tracer.spanBuilder(finalSpanName)
                .setAllAttributes(defaultAttributes);
            return spanBuilder.startSpan();
        }

        @Override
        public Span startSpan(Class<? extends Plugin> pluginClass, String spanName, Attributes additionalAttributes) {
            var finalSpanName = "WORKER - " + pluginClass.getName() + " - " + spanName;
            var spanBuilder = tracer.spanBuilder(finalSpanName);
            if (additionalAttributes != null) {
                spanBuilder.setAllAttributes(additionalAttributes);
            }
            var defaultAttributes = TraceUtils.attributesFrom(runContext); // always last so they cannot be overridden
            spanBuilder.setAllAttributes(defaultAttributes);
            return spanBuilder.startSpan();
        }
    }
}
