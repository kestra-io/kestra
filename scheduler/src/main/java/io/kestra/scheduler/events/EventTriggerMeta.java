package io.kestra.scheduler.events;

import java.util.List;

import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.plugin.core.trigger.Event;

import io.micronaut.core.annotation.Nullable;

/**
 * An {@link Event} trigger as authored in the last non-draft revision of its flow, before governance is applied.
 */
public record EventTriggerMeta(
    String tenantId,
    String namespace,
    String flowId,
    int flowRevision,
    String triggerId,
    List<String> types,
    @Nullable String when,
    FlowWithSource flow,
    Event trigger) {
}
