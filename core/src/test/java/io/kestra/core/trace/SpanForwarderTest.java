package io.kestra.core.trace;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import io.kestra.core.models.tasks.runners.otlp.OtlpRecord;
import io.kestra.core.runners.RunContext;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.IdGenerator;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SpanForwarderTest {
    private static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    private static final String TASK_RUN_SPAN_ID = "b7ad6b7169203331";
    private static final long START = 1_700_000_000_000_000_000L;

    private final SpanForwarder forwarder = new SpanForwarder();
    private final List<SpanData> exported = new ArrayList<>();

    private SdkTracerProvider tracerProvider;
    private RunContext runContext;

    @BeforeEach
    void setUp() throws Exception {
        tracerProvider = newTracerProvider(new KestraIdGenerator());
        setOpenTelemetry(Optional.of(openTelemetry(tracerProvider)));

        runContext = mock(RunContext.class);
        when(runContext.getTraceParent()).thenReturn("00-" + TRACE_ID + "-" + TASK_RUN_SPAN_ID + "-01");
        when(runContext.logger()).thenReturn(LoggerFactory.getLogger(SpanForwarderTest.class));
        when(runContext.flowInfo()).thenReturn(new RunContext.FlowInfo("tenant", "io.kestra.tests", "flow", 1));
        when(runContext.getVariables()).thenReturn(Map.of("execution", Map.of("id", "execution")));
        when(runContext.taskRunInfo()).thenReturn(new RunContext.TaskRunInfo("execution", "task", "taskrun", null));
    }

    @AfterEach
    void tearDown() {
        tracerProvider.close();
    }

    @Test
    void shouldAttachSpanToTaskRunWhenItHasNoParentSpanId() {
        // When
        forwarder.forward(resourceSpans(span("root", "1111111111111111", null)), runContext);

        // Then
        assertThat(exported).singleElement().satisfies(span -> {
            assertThat(span.getTraceId()).isEqualTo(TRACE_ID);
            assertThat(span.getParentSpanId()).isEqualTo(TASK_RUN_SPAN_ID);
        });
    }

    @Test
    void shouldNestSpanUnderForwardedParentWhenParentSpanIdIsKnown() {
        // When
        forwarder.forward(resourceSpans(span("parent", "1111111111111111", null), span("child", "2222222222222222", "1111111111111111")), runContext);

        // Then
        SpanData parent = byName("parent");
        SpanData child = byName("child");
        assertThat(child.getTraceId()).isEqualTo(TRACE_ID);
        assertThat(child.getParentSpanId()).isEqualTo(parent.getSpanId());
    }

    @Test
    void shouldAttachSpanToTaskRunWhenParentSpanIdIsUnknown() {
        // When
        forwarder.forward(resourceSpans(span("orphan", "2222222222222222", "9999999999999999")), runContext);

        // Then
        assertThat(exported).singleElement().satisfies(span -> assertThat(span.getParentSpanId()).isEqualTo(TASK_RUN_SPAN_ID));
    }

    @Test
    void shouldMapKindStatusTimestampsEventsAndAttributesWhenForwardingSpan() {
        // Given
        OtlpRecord.Span otlpSpan = new OtlpRecord.Span(
            null, "1111111111111111", null, "call", 3, START, START + 5_000_000L,
            List.of(keyValue("http.method", "GET")),
            List.of(new OtlpRecord.SpanEvent(START + 1_000_000L, "retry", List.of(keyValue("attempt", "2")))),
            List.of(new OtlpRecord.SpanLink("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "bbbbbbbbbbbbbbbb", List.of(keyValue("rel", "follows")))),
            new OtlpRecord.SpanStatus(2, "boom")
        );
        OtlpRecord.ResourceSpans resourceSpans = new OtlpRecord.ResourceSpans(
            new OtlpRecord.Resource(List.of(keyValue("service.name", "my-script"))),
            List.of(new OtlpRecord.ScopeSpans(new OtlpRecord.Scope("my-scope", "1.0", null), List.of(otlpSpan), null)),
            null
        );

        // When
        forwarder.forward(List.of(resourceSpans), runContext);

        // Then
        assertThat(exported).singleElement().satisfies(span -> {
            assertThat(span.getName()).isEqualTo("call");
            assertThat(span.getKind()).isEqualTo(SpanKind.CLIENT);
            assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
            assertThat(span.getStatus().getDescription()).isEqualTo("boom");
            assertThat(span.getStartEpochNanos()).isEqualTo(START);
            assertThat(span.getEndEpochNanos()).isEqualTo(START + 5_000_000L);
            assertThat(span.getInstrumentationScopeInfo().getName()).isEqualTo("my-scope");
            assertThat(span.getInstrumentationScopeInfo().getVersion()).isEqualTo("1.0");
            assertThat(span.getAttributes().get(AttributeKey.stringKey("http.method"))).isEqualTo("GET");
            assertThat(span.getAttributes().get(AttributeKey.stringKey("service.name"))).isEqualTo("my-script");
            assertThat(span.getAttributes().get(TraceUtils.ATTR_TENANT_ID)).isEqualTo("tenant");
            assertThat(span.getAttributes().get(TraceUtils.ATTR_EXECUTION_ID)).isEqualTo("execution");
            assertThat(span.getEvents()).singleElement().satisfies(event -> {
                assertThat(event.getName()).isEqualTo("retry");
                assertThat(event.getEpochNanos()).isEqualTo(START + 1_000_000L);
            });
            assertThat(span.getLinks()).singleElement().satisfies(link -> {
                assertThat(link.getSpanContext().getTraceId()).isEqualTo("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
                assertThat(link.getSpanContext().getSpanId()).isEqualTo("bbbbbbbbbbbbbbbb");
            });
        });
    }

    @Test
    void shouldForwardNothingWhenOpenTelemetryIsNotAvailable() throws Exception {
        // Given
        setOpenTelemetry(Optional.empty());

        // When
        forwarder.forward(resourceSpans(span("root", "1111111111111111", null)), runContext);

        // Then
        assertThat(exported).isEmpty();
    }

    @Test
    void shouldNestSpansUnderTheirParentsWhenChildrenAreListedFirst() {
        // Given, as exporters emit the spans when they end
        List<OtlpRecord.ResourceSpans> resourceSpans = resourceSpans(
            span("grandchild", "3333333333333333", "2222222222222222"),
            span("child", "2222222222222222", "1111111111111111"),
            span("parent", "1111111111111111", null)
        );

        // When
        forwarder.forward(resourceSpans, runContext);

        // Then
        assertThat(exported).hasSize(3);
        SpanData parent = byName("parent");
        SpanData child = byName("child");
        SpanData grandchild = byName("grandchild");
        assertThat(parent.getParentSpanId()).isEqualTo(TASK_RUN_SPAN_ID);
        assertThat(child.getParentSpanId()).isEqualTo(parent.getSpanId());
        assertThat(grandchild.getParentSpanId()).isEqualTo(child.getSpanId());
    }

    @Test
    void shouldForwardEverySpanWhenParentSpanIdsFormACycle() {
        // When
        forwarder.forward(resourceSpans(span("a", "1111111111111111", "2222222222222222"), span("b", "2222222222222222", "1111111111111111")), runContext);

        // Then
        assertThat(exported).extracting(SpanData::getName).containsExactlyInAnyOrder("a", "b");
    }

    @Test
    void shouldKeepRunContextAttributesWhenSpanAttributesCollide() {
        // Given
        OtlpRecord.Span forged = new OtlpRecord.Span(
            null, "1111111111111111", null, "forged", null, START, START + 1_000_000L,
            List.of(keyValue(TraceUtils.ATTR_TENANT_ID.getKey(), "other-tenant"), keyValue("custom", "value")),
            null, null, null
        );

        // When
        forwarder.forward(resourceSpans(forged), runContext);

        // Then
        assertThat(exported).singleElement().satisfies(span -> {
            assertThat(span.getAttributes().get(TraceUtils.ATTR_TENANT_ID)).isEqualTo("tenant");
            assertThat(span.getAttributes().get(AttributeKey.stringKey("custom"))).isEqualTo("value");
        });
    }

    @Test
    void shouldKeepSpanIdsAndNestChildForwardedBeforeItsParent() {
        // Given, the child comes from an earlier record than its parent
        forwarder.forward(resourceSpans(traced("child", "2222222222222222", "1111111111111111")), runContext);
        forwarder.forward(resourceSpans(traced("parent", "1111111111111111", TASK_RUN_SPAN_ID)), runContext);

        // Then
        SpanData parent = byName("parent");
        SpanData child = byName("child");
        assertThat(parent.getSpanId()).isEqualTo("1111111111111111");
        assertThat(parent.getParentSpanId()).isEqualTo(TASK_RUN_SPAN_ID);
        assertThat(child.getSpanId()).isEqualTo("2222222222222222");
        assertThat(child.getParentSpanId()).isEqualTo("1111111111111111");
    }

    @Test
    void shouldNotKeepSpanIdsWhenSpanBelongsToAnotherTrace() {
        // When
        forwarder.forward(resourceSpans(new OtlpRecord.Span("ffffffffffffffffffffffffffffffff", "1111111111111111", null, "foreign", null, START, START + 1L, null, null, null, null)), runContext);

        // Then
        assertThat(exported).singleElement().satisfies(span -> {
            assertThat(span.getSpanId()).isNotEqualTo("1111111111111111");
            assertThat(span.getParentSpanId()).isEqualTo(TASK_RUN_SPAN_ID);
        });
    }

    @Test
    void shouldNotKeepSpanIdWhenItIsInvalid() {
        // When
        forwarder.forward(resourceSpans(traced("zero", "0000000000000000", null), traced("child", "2222222222222222", "0000000000000000")), runContext);

        // Then
        assertThat(byName("zero").getSpanContext().isValid()).isTrue();
        assertThat(byName("zero").getParentSpanId()).isEqualTo(TASK_RUN_SPAN_ID);
        assertThat(byName("child").getTraceId()).isEqualTo(TRACE_ID);
        assertThat(byName("child").getParentSpanId()).isEqualTo(byName("zero").getSpanId());
    }

    @Test
    void shouldNotKeepSpanIdWhenItIsTheWorkerSpanIdOrItsOwnParent() {
        // When
        forwarder.forward(resourceSpans(traced("reuse", TASK_RUN_SPAN_ID, TASK_RUN_SPAN_ID), traced("self", "1111111111111111", "1111111111111111")), runContext);

        // Then
        assertThat(byName("reuse").getSpanId()).isNotEqualTo(TASK_RUN_SPAN_ID);
        assertThat(byName("reuse").getParentSpanId()).isEqualTo(TASK_RUN_SPAN_ID);
        assertThat(byName("self").getSpanId()).isNotEqualTo("1111111111111111");
        assertThat(byName("self").getParentSpanId()).isEqualTo(TASK_RUN_SPAN_ID);
    }

    @Test
    void shouldKeepOnlyTheFirstSpanIdWhenItIsUsedTwice() {
        // When
        forwarder.forward(resourceSpans(traced("first", "1111111111111111", null), traced("second", "1111111111111111", null)), runContext);

        // Then
        assertThat(byName("first").getSpanId()).isEqualTo("1111111111111111");
        assertThat(byName("second").getSpanId()).isNotEqualTo("1111111111111111");
    }

    @Test
    void shouldFallBackToTaskRunWhenSdkIgnoresTheForcedSpanId() throws Exception {
        // Given
        tracerProvider.close();
        tracerProvider = newTracerProvider(IdGenerator.random());
        setOpenTelemetry(Optional.of(openTelemetry(tracerProvider)));

        // When
        forwarder.forward(resourceSpans(traced("first", "1111111111111111", TASK_RUN_SPAN_ID)), runContext);
        forwarder.forward(resourceSpans(traced("orphan", "2222222222222222", "9999999999999999")), runContext);

        // Then
        assertThat(byName("orphan").getParentSpanId()).isEqualTo(TASK_RUN_SPAN_ID);
    }

    private SdkTracerProvider newTracerProvider(IdGenerator idGenerator) {
        return SdkTracerProvider.builder()
            .setIdGenerator(idGenerator)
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
    }

    private static OpenTelemetry openTelemetry(SdkTracerProvider provider) {
        return OpenTelemetrySdk.builder()
            .setTracerProvider(provider)
            .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
            .build();
    }

    private static OtlpRecord.Span traced(String name, String spanId, String parentSpanId) {
        return new OtlpRecord.Span(TRACE_ID, spanId, parentSpanId, name, null, START, START + 1_000_000L, null, null, null, null);
    }

    private SpanData byName(String name) {
        return exported.stream().filter(span -> name.equals(span.getName())).findFirst().orElseThrow();
    }

    private void setOpenTelemetry(Optional<OpenTelemetry> openTelemetry) throws Exception {
        Field field = SpanForwarder.class.getDeclaredField("openTelemetry");
        field.setAccessible(true);
        field.set(forwarder, openTelemetry);
    }

    private static List<OtlpRecord.ResourceSpans> resourceSpans(OtlpRecord.Span... spans) {
        return List.of(new OtlpRecord.ResourceSpans(
            null,
            List.of(new OtlpRecord.ScopeSpans(null, List.of(spans), null)),
            null
        ));
    }

    private static OtlpRecord.Span span(String name, String spanId, String parentSpanId) {
        return new OtlpRecord.Span(null, spanId, parentSpanId, name, null, START, START + 1_000_000L, null, null, null, null);
    }

    private static OtlpRecord.KeyValue keyValue(String key, String value) {
        return new OtlpRecord.KeyValue(key, new OtlpRecord.AnyValue(value, null, null, null, null, null, null));
    }
}
