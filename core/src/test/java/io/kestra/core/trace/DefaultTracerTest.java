package io.kestra.core.trace;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.kestra.core.runners.RunContext;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DefaultTracerTest {
    private static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    private static final String PARENT_SPAN_ID = "b7ad6b7169203331";
    private static final String PARENT_TRACE_PARENT = "00-" + TRACE_ID + "-" + PARENT_SPAN_ID + "-01";

    private final List<SpanData> exported = new ArrayList<>();
    private final AtomicReference<String> traceParent = new AtomicReference<>(PARENT_TRACE_PARENT);

    private SdkTracerProvider tracerProvider;
    private RunContext runContext;

    @BeforeEach
    void setUp() {
        tracerProvider = SdkTracerProvider.builder()
            .addSpanProcessor(SimpleSpanProcessor.create(new SpanExporter() {
                @Override
                public CompletableResultCode export(Collection<SpanData> spans) {
                    exported.addAll(spans);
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
            }))
            .build();

        runContext = mock(RunContext.class);
        when(runContext.getTraceParent()).thenAnswer(invocation -> traceParent.get());
        doAnswer(invocation -> {
            traceParent.set(invocation.getArgument(0));
            return null;
        }).when(runContext).setTraceParent(any());
        when(runContext.flowInfo()).thenReturn(new RunContext.FlowInfo("tenant", "io.kestra.tests", "flow", 1));
        when(runContext.getVariables()).thenReturn(Map.of("execution", Map.of("id", "execution")));
        when(runContext.taskRunInfo()).thenReturn(new RunContext.TaskRunInfo("execution", "task", "taskrun", null));
    }

    @AfterEach
    void tearDown() {
        tracerProvider.close();
    }

    @Test
    void shouldPointRunContextAtTheNewSpanWhileTheCallableRunsWhenTracing() {
        // Given
        OpenTelemetry openTelemetry = OpenTelemetrySdk.builder()
            .setTracerProvider(tracerProvider)
            .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
            .build();
        DefaultTracer tracer = new DefaultTracer(openTelemetry, openTelemetry.getTracer("test"), "WORKER", TraceLevel.DEFAULT, Attributes.empty());

        // When
        String traceParentInsideTheSpan = tracer.inCurrentContext(runContext, "task", () -> runContext.getTraceParent());

        // Then, spans created from this run context, like the ones kotlp forwards, are children of the worker span
        assertThat(exported).singleElement().satisfies(span -> {
            assertThat(span.getTraceId()).isEqualTo(TRACE_ID);
            assertThat(span.getParentSpanId()).isEqualTo(PARENT_SPAN_ID);
            assertThat(traceParentInsideTheSpan).isEqualTo("00-" + TRACE_ID + "-" + span.getSpanId() + "-01");
        });
        assertThat(runContext.getTraceParent()).isEqualTo(PARENT_TRACE_PARENT);
    }

    @Test
    void shouldRestoreTraceParentWhenTheCallableFails() {
        // Given
        OpenTelemetry openTelemetry = OpenTelemetrySdk.builder()
            .setTracerProvider(tracerProvider)
            .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
            .build();
        DefaultTracer tracer = new DefaultTracer(openTelemetry, openTelemetry.getTracer("test"), "WORKER", TraceLevel.DEFAULT, Attributes.empty());

        // When
        assertThatThrownBy(() -> tracer.inCurrentContext(runContext, "task", () -> {
            throw new IllegalStateException("failed");
        })).isInstanceOf(IllegalStateException.class);

        // Then
        assertThat(runContext.getTraceParent()).isEqualTo(PARENT_TRACE_PARENT);
    }

    @Test
    void shouldKeepTraceParentWhenSpanIsNotRecorded() {
        // Given
        OpenTelemetry openTelemetry = OpenTelemetry.noop();
        DefaultTracer tracer = new DefaultTracer(openTelemetry, openTelemetry.getTracer("test"), "WORKER", TraceLevel.DEFAULT, Attributes.empty());

        // When
        String traceParentInsideTheSpan = tracer.inCurrentContext(runContext, "task", () -> runContext.getTraceParent());

        // Then
        assertThat(traceParentInsideTheSpan).isEqualTo(PARENT_TRACE_PARENT);
        assertThat(Span.current().getSpanContext().isValid()).isFalse();
    }
}
