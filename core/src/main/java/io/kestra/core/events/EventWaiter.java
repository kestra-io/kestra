package io.kestra.core.events;

import java.util.List;

import io.kestra.core.models.HasUID;

/**
 * A WaitForEvent task run waiting for an event on one subject, as registered in the {@link WaiterStateStore}.
 */
public record EventWaiter(
    String tenantId,
    String namespace,
    String flowId,
    String executionId,
    String taskRunId,
    String partitionKey,
    List<String> types,
    List<String> failOn,
    List<String> externalTenants,
    int vNode
) implements HasUID {
    public EventWaiter {
        types = types == null ? List.of() : List.copyOf(types);
        failOn = failOn == null ? List.of() : List.copyOf(failOn);
        externalTenants = externalTenants == null ? List.of() : List.copyOf(externalTenants);
    }

    @Override
    public String uid() {
        return taskRunId;
    }
}
