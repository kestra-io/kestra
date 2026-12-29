package io.kestra.core.trace;

import io.opentelemetry.sdk.trace.IdGenerator;
import jakarta.inject.Singleton;

import java.util.function.Supplier;

/** Random ids like the SDK default, except for the span id {@link SpanForwarder} forces while a supplier runs. */
@Singleton
public class KestraIdGenerator implements IdGenerator {
    private static final ScopedValue<String> FORCED_SPAN_ID = ScopedValue.newInstance();

    static <T> T withSpanId(String spanId, Supplier<T> supplier) {
        return ScopedValue.where(FORCED_SPAN_ID, spanId).call(supplier::get);
    }

    @Override
    public String generateSpanId() {
        return FORCED_SPAN_ID.isBound() ? FORCED_SPAN_ID.get() : IdGenerator.random().generateSpanId();
    }

    @Override
    public String generateTraceId() {
        return IdGenerator.random().generateTraceId();
    }
}
