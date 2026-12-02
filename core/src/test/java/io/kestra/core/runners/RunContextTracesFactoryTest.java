package io.kestra.core.runners;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.kestra.core.trace.TraceUtils;
import io.kestra.plugin.core.log.Log;

import io.micronaut.context.ApplicationContext;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RunContextTracesFactoryTest {
    private final RunContextTracesFactory factory = new RunContextTracesFactory();
    private final List<SpanData> exported = new ArrayList<>();

    private SdkTracerProvider tracerProvider;
    private OpenTelemetry openTelemetry;
    private ApplicationContext applicationContext;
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
        openTelemetry = OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build();

        runContext = mock(RunContext.class);
        when(runContext.flowInfo()).thenReturn(new RunContext.FlowInfo("tenant", "io.kestra.tests", "flow", 1));
        when(runContext.getVariables()).thenReturn(Map.of("execution", Map.of("id", "execution")));
        when(runContext.taskRunInfo()).thenReturn(new RunContext.TaskRunInfo("execution", "task", "taskrun", null));

        applicationContext = mock(ApplicationContext.class);
    }

    @AfterEach
    void tearDown() {
        tracerProvider.close();
    }

    @Test
    void shouldFallBackToNoopWhenNoOpenTelemetryBeanExists() {
        // Given
        when(applicationContext.findBean(OpenTelemetry.class)).thenReturn(Optional.empty());
        when(applicationContext.findBean(Tracer.class)).thenReturn(Optional.empty());

        // When
        Traces traces = factory.create(applicationContext, runContext);
        Span span = traces.startSpan(Log.class, "noop");
        span.end();

        // Then
        assertThat(traces.getOpenTelemetry()).isNotNull();
        assertThat(traces.getTracer()).isNotNull();
        assertThat(span.isRecording()).isFalse();
    }

    @Test
    void shouldNameSpanAfterPluginAndAddRunContextAttributesWhenStartingSpan() {
        // Given
        when(applicationContext.findBean(OpenTelemetry.class)).thenReturn(Optional.of(openTelemetry));
        when(applicationContext.findBean(Tracer.class)).thenReturn(Optional.of(openTelemetry.getTracer("test")));
        Traces traces = factory.create(applicationContext, runContext);

        // When
        traces.startSpan(Log.class, "my-span").end();

        // Then
        assertThat(exported).singleElement().satisfies(span -> {
            assertThat(span.getName()).isEqualTo("WORKER - " + Log.class.getName() + " - my-span");
            assertThat(span.getAttributes().get(TraceUtils.ATTR_TENANT_ID)).isEqualTo("tenant");
            assertThat(span.getAttributes().get(TraceUtils.ATTR_NAMESPACE)).isEqualTo("io.kestra.tests");
            assertThat(span.getAttributes().get(TraceUtils.ATTR_FLOW_ID)).isEqualTo("flow");
            assertThat(span.getAttributes().get(TraceUtils.ATTR_EXECUTION_ID)).isEqualTo("execution");
            assertThat(span.getAttributes().get(TraceUtils.ATTR_TASK_ID)).isEqualTo("task");
        });
    }

    @Test
    void shouldKeepRunContextAttributesWhenAdditionalAttributesCollide() {
        // Given
        when(applicationContext.findBean(OpenTelemetry.class)).thenReturn(Optional.of(openTelemetry));
        when(applicationContext.findBean(Tracer.class)).thenReturn(Optional.of(openTelemetry.getTracer("test")));
        Traces traces = factory.create(applicationContext, runContext);
        Attributes additional = Attributes.builder()
            .put(TraceUtils.ATTR_NAMESPACE, "forged.namespace")
            .put(AttributeKey.stringKey("custom"), "value")
            .build();

        // When
        traces.startSpan(Log.class, "my-span", additional).end();

        // Then
        assertThat(exported).singleElement().satisfies(span -> {
            assertThat(span.getAttributes().get(TraceUtils.ATTR_NAMESPACE)).isEqualTo("io.kestra.tests");
            assertThat(span.getAttributes().get(AttributeKey.stringKey("custom"))).isEqualTo("value");
        });
    }

    @Test
    void shouldStillAddRunContextAttributesWhenAdditionalAttributesAreNull() {
        // Given
        when(applicationContext.findBean(OpenTelemetry.class)).thenReturn(Optional.of(openTelemetry));
        when(applicationContext.findBean(Tracer.class)).thenReturn(Optional.of(openTelemetry.getTracer("test")));
        Traces traces = factory.create(applicationContext, runContext);

        // When
        traces.startSpan(Log.class, "my-span", null).end();

        // Then
        assertThat(exported).singleElement().satisfies(span -> assertThat(span.getAttributes().get(TraceUtils.ATTR_NAMESPACE)).isEqualTo("io.kestra.tests"));
    }
}
