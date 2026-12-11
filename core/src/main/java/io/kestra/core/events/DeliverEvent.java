package io.kestra.core.events;

import java.time.Instant;
import java.util.Map;

import io.kestra.core.executor.command.ExecutionCommand;

/**
 * An execution command handing a matching {@link Event} to a waiting WaitForEvent task run.
 */
public record DeliverEvent(String tenantId,
    String namespace,
    String flowId,
    String executionId,
    String taskRunId,
    Map<String, Object> event,
    boolean failed,
    Instant timestamp,
    EventId eventId) implements ExecutionCommand {
}
