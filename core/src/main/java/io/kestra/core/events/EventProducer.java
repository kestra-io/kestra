package io.kestra.core.events;

/**
 * The flow, execution and task run that emitted an {@link Event}.
 */
public record EventProducer(String flowId, String executionId, String taskRunId) {
}
