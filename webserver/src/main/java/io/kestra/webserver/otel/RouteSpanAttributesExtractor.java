package io.kestra.webserver.otel;

import java.util.Set;

import io.kestra.core.trace.TraceUtils;
import io.kestra.webserver.tenants.TenantValidationFilter;

import io.micronaut.context.annotation.Requires;
import io.micronaut.http.BasicHttpAttributes;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.uri.UriMatchInfo;
import io.micronaut.tracing.opentelemetry.instrument.http.server.MicronautHttpServerTelemetryFactory.Server;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.context.Context;
import io.opentelemetry.instrumentation.api.instrumenter.AttributesExtractor;
import jakarta.annotation.Nullable;
import jakarta.inject.Singleton;

/**
 * Adds the tenant, namespace, flow id, execution id, task run id and id of the route, when it has them, to the span of an HTTP request.
 * <p>
 * The flow id is only read from the {@code flowId} path variable as {@code id} is also the id of other resources, like policies or test suites:
 * it is exposed as is under its own attribute, so on the flow routes it holds the flow id.
 * <p>
 * The attributes come from the path, so they are only added once the request ended without being rejected, otherwise a caller could attach spans to any tenant or execution.
 */
@Singleton
@Server
@Requires(beans = OpenTelemetry.class)
public class RouteSpanAttributesExtractor implements AttributesExtractor<HttpRequest<Object>, HttpResponse<Object>> {
    private static final Set<Integer> REJECTED_STATUS_CODES = Set.of(
        HttpStatus.BAD_REQUEST.getCode(),
        HttpStatus.UNAUTHORIZED.getCode(),
        HttpStatus.FORBIDDEN.getCode(),
        HttpStatus.NOT_FOUND.getCode()
    );

    @Override
    public void onStart(AttributesBuilder attributes, Context parentContext, HttpRequest<Object> request) {
        // Nothing is added before the request is authorized, see onEnd.
    }

    @Override
    public void onEnd(AttributesBuilder attributes, Context context, HttpRequest<Object> request, @Nullable HttpResponse<Object> response, @Nullable Throwable error) {
        if (error != null || response == null || REJECTED_STATUS_CODES.contains(response.code())) {
            return;
        }

        BasicHttpAttributes.getRouteMatchInfo(request)
            .map(UriMatchInfo::getVariableValues)
            .ifPresent(variables -> {
                put(attributes, TraceUtils.ATTR_TENANT_ID, variables.get(TenantValidationFilter.TENANT_PATH_ATTRIBUTES));
                put(attributes, TraceUtils.ATTR_NAMESPACE, variables.get("namespace"));
                put(attributes, TraceUtils.ATTR_FLOW_ID, variables.get("flowId"));
                put(attributes, TraceUtils.ATTR_EXECUTION_ID, variables.get("executionId"));
                put(attributes, TraceUtils.ATTR_TASK_RUN_ID, variables.get("taskRunId"));
                put(attributes, TraceUtils.ATTR_ID, variables.get("id"));
            });
    }

    private static void put(AttributesBuilder attributes, AttributeKey<String> key, @Nullable Object value) {
        if (value != null) {
            attributes.put(key, value.toString());
        }
    }
}
