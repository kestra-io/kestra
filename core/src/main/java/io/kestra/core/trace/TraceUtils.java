package io.kestra.core.trace;

import java.util.Map;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.runners.RunContext;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanContext;
import jakarta.annotation.Nullable;

public final class TraceUtils {
    public static final AttributeKey<String> ATTR_UID = AttributeKey.stringKey("kestra.uid");

    public static final AttributeKey<String> ATTR_TENANT_ID = AttributeKey.stringKey("kestra.tenantId");
    public static final AttributeKey<String> ATTR_NAMESPACE = AttributeKey.stringKey("kestra.namespace");
    public static final AttributeKey<String> ATTR_FLOW_ID = AttributeKey.stringKey("kestra.flowId");
    public static final AttributeKey<String> ATTR_EXECUTION_ID = AttributeKey.stringKey("kestra.executionId");
    public static final AttributeKey<String> ATTR_TASK_ID = AttributeKey.stringKey("kestra.taskId");
    public static final AttributeKey<String> ATTR_TASK_RUN_ID = AttributeKey.stringKey("kestra.taskRunId");
    public static final AttributeKey<String> ATTR_ID = AttributeKey.stringKey("kestra.id");
    public static final AttributeKey<String> ATTR_STATE = AttributeKey.stringKey("kestra.state");

    public static final AttributeKey<String> ATTR_SOURCE = AttributeKey.stringKey("kestra.source");

    private TraceUtils() {
    }

    public static Attributes attributesFrom(Execution execution) {
        var builder = Attributes.builder()
            .put(ATTR_NAMESPACE, execution.getNamespace())
            .put(ATTR_FLOW_ID, execution.getFlowId())
            .put(ATTR_EXECUTION_ID, execution.getId());

        if (execution.getTenantId() != null) {
            builder.put(ATTR_TENANT_ID, execution.getTenantId());
        }

        return builder.build();
    }

    @SuppressWarnings("unchecked")
    public static Attributes attributesFrom(RunContext runContext) {
        var flowInfo = runContext.flowInfo();
        var execution = (Map<String, Object>) runContext.getVariables().get("execution");
        var executionId = execution != null ? (String) execution.get("id") : null;

        var builder = Attributes.builder()
            .put(ATTR_NAMESPACE, flowInfo.namespace())
            .put(ATTR_FLOW_ID, flowInfo.id());

        if (executionId != null) {
            builder.put(ATTR_EXECUTION_ID, executionId);
        }

        if (flowInfo.tenantId() != null) {
            builder.put(ATTR_TENANT_ID, flowInfo.tenantId());
        }

        var taskRunInfo = runContext.taskRunInfo();
        if (taskRunInfo != null && taskRunInfo.taskId() != null) {
            builder.put(ATTR_TASK_ID, taskRunInfo.taskId());
        }

        return builder.build();
    }

    /**
     * Formats a span context as a W3C {@code traceparent}, or returns {@code null} if it is not valid (tracing disabled).
     */
    @Nullable
    public static String traceParent(SpanContext spanContext) {
        if (!spanContext.isValid()) {
            return null;
        }
        return "00-" + spanContext.getTraceId() + "-" + spanContext.getSpanId() + "-" + spanContext.getTraceFlags().asHex();
    }

    public static Attributes attributesFrom(Class<?> clazz) {
        return Attributes.builder().put(ATTR_SOURCE, clazz.getName()).build();
    }
}
