package io.kestra.core.models.assets;

import java.time.Instant;
import java.util.Map;

import io.kestra.core.models.HasUID;
import io.kestra.core.models.flows.FlowId;
import io.kestra.core.models.flows.State;
import io.kestra.core.utils.IdUtils;

import io.micronaut.core.annotation.Nullable;

/**
 * Represents an entity that used an asset
 *
 * @param trigger what started the execution, {@code null} for a manual run or when not known
 */
public record AssetUser(String tenantId, String namespace, String flowId, Integer flowRevision, String executionId, String taskId, String taskRunId,
    State.Type state, Instant startDate, Instant endDate, @Nullable Trigger trigger) implements HasUID {

    public AssetUser(String tenantId, String namespace, String flowId, Integer flowRevision, String executionId, String taskId, String taskRunId,
        State.Type state, Instant startDate, Instant endDate) {
        this(tenantId, namespace, flowId, flowRevision, executionId, taskId, taskRunId, state, startDate, endDate, null);
    }

    public String uid() {
        return IdUtils.fromParts(tenantId, namespace, flowId, String.valueOf(flowRevision), executionId, taskRunId);
    }

    public FlowId toFlowId() {
        return FlowId.of(tenantId, namespace, flowId, flowRevision);
    }

    /**
     * The trigger of the execution, as {@code trigger._context} gives it to the tasks.
     */
    public record Trigger(String type, String id) {
        /**
         * @return the trigger of the execution the variables were rendered for, {@code null} when no trigger started it
         */
        @Nullable
        public static Trigger of(Map<String, Object> variables) {
            if (variables.get("trigger") instanceof Map<?, ?> trigger
                && trigger.get("_context") instanceof Map<?, ?> context
                && context.get("type") instanceof String type
                && context.get("id") instanceof String id) {
                return new Trigger(type, id);
            }
            return null;
        }
    }
}
