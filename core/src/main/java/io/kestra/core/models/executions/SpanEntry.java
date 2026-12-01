package io.kestra.core.models.executions;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import io.kestra.core.models.HasUID;
import io.kestra.core.models.TenantInterface;
import io.kestra.core.queues.event.DispatchEvent;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.validations.TenantId;

import io.swagger.v3.oas.annotations.Hidden;
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Value;

/**
 * An OpenTelemetry span collected by Kestra.
 * <p>
 * A span always belongs to a tenant, but not always to a namespace or to an execution (a webserver request for example),
 * so {@code namespace}, {@code flowId}, {@code executionId} and {@code taskId} are nullable.
 */
@Value
@Builder(toBuilder = true)
public class SpanEntry implements TenantInterface, DispatchEvent, HasUID {
    @Hidden
    @TenantId
    @NotNull
    String tenantId;

    @Nullable
    String namespace;

    @Nullable
    String flowId;

    @Nullable
    String executionId;

    @Nullable
    String taskId;

    @NotNull
    String traceId;

    @NotNull
    String spanId;

    @Nullable
    String parentSpanId;

    @NotNull
    String name;

    @Nullable
    String kind;

    @NotNull
    Instant startDate;

    @Nullable
    Instant endDate;

    @Nullable
    String statusCode;

    @Nullable
    String statusMessage;

    @Nullable
    String serviceName;

    @Nullable
    Map<String, Object> attributes;

    @Nullable
    List<SpanEvent> events;

    /**
     * An event recorded on a span, for example an exception.
     */
    public record SpanEvent(String name, Instant timestamp, @Nullable Map<String, Object> attributes) {
    }

    @Override
    public String uid() {
        return IdUtils.fromParts(traceId, spanId);
    }

    @Override
    public String key() {
        return uid();
    }
}
