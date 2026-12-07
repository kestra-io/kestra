package io.kestra.core.executor.command;

import java.time.Instant;

import io.kestra.core.events.Actor;
import io.kestra.core.events.EventId;
import io.kestra.core.models.executions.Execution;

import jakarta.annotation.Nullable;

public record ResubmitTaskRun(
    String tenantId,
    String namespace,
    String flowId,
    String executionId,
    Instant timestamp,
    EventId eventId,
    String taskRunId,
    @Nullable String operationId,
    @Nullable Actor actor) implements ExecutionCommand {
    public static ResubmitTaskRun from(Execution execution, String taskRunId) {
        return new ResubmitTaskRun(
            execution.getTenantId(),
            execution.getNamespace(),
            execution.getFlowId(),
            execution.getId(),
            Instant.now(),
            EventId.create(),
            taskRunId,
            null,
            null
        );
    }

    public ResubmitTaskRun withOperationId(String operationId) {
        return new ResubmitTaskRun(tenantId, namespace, flowId, executionId, timestamp, eventId, taskRunId, operationId, actor);
    }

    public ResubmitTaskRun withActor(Actor actor) {
        return new ResubmitTaskRun(tenantId, namespace, flowId, executionId, timestamp, eventId, taskRunId, operationId, actor);
    }
}
