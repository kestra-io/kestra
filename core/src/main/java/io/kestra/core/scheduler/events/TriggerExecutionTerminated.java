package io.kestra.core.scheduler.events;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import io.kestra.core.contexts.KestraContext;
import io.kestra.core.events.EventId;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionTrigger;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.triggers.TriggerId;
import io.kestra.core.models.triggers.InternalTrigger;
import io.kestra.core.plugins.PluginRegistry;
import io.kestra.plugin.core.flow.Subflow;
import io.kestra.plugin.core.trigger.Flow;
import io.kestra.plugin.core.trigger.Webhook;
import io.micronaut.context.exceptions.NoSuchBeanException;

/**
 * A trigger execution terminated.
 */
public record TriggerExecutionTerminated(
    TriggerId id,
    String executionId,
    State.Type executionState,
    long dispatchEpoch,
    Instant timestamp,
    EventId eventId) implements TriggerEvent {
    private static final Map<String, Boolean> INTERNAL_TYPES = new ConcurrentHashMap<>();

    public TriggerExecutionTerminated(TriggerId id, String executionId, State.Type executionState) {
        this(id, executionId, executionState, 0L);
    }

    public TriggerExecutionTerminated(TriggerId id, String executionId, State.Type executionState, long dispatchEpoch) {
        this(id, executionId, executionState, dispatchEpoch, Instant.now(), EventId.create());
    }

    /**
     * Creates the termination event of the given execution in its current state.
     *
     * @return the event, or empty if the execution was not started by a trigger whose state the scheduler manages.
     */
    public static Optional<TriggerExecutionTerminated> of(Execution execution) {
        return managedTriggerId(execution)
            .map(triggerId -> new TriggerExecutionTerminated(triggerId, execution.getId(), execution.getState().getCurrent()));
    }

    /**
     * @return the id of the trigger that started the given execution, or empty if the scheduler doesn't manage its state.
     */
    static Optional<TriggerId> managedTriggerId(Execution execution) {
        return managedTriggerId(execution.getTenantId(), execution.getNamespace(), execution.getFlowId(), execution.getTrigger());
    }

    static Optional<TriggerId> managedTriggerId(String tenantId, String namespace, String flowId, ExecutionTrigger trigger) {
        if (trigger == null) {
            return Optional.empty();
        }
        // The scheduler didn't manage states for the WebHook and the Flow trigger
        String type = trigger.getType();
        if (Webhook.class.getName().equals(type) || Flow.class.getName().equals(type) || Subflow.class.getName().equals(type)) {
            return Optional.empty();
        }
        if (isInternal(type)) {
            return Optional.empty();
        }
        return Optional.of(TriggerId.of(tenantId, namespace, flowId, trigger.getId()));
    }

    private static boolean isInternal(String type) {
        return isInternal(type, pluginRegistry());
    }

    /** Only a type that resolved is cached, so a plugin installed later is still looked up. */
    static boolean isInternal(String type, Optional<PluginRegistry> pluginRegistry) {
        if (type == null) {
            return false;
        }
        Boolean cached = INTERNAL_TYPES.get(type);
        if (cached != null) {
            return cached;
        }
        Optional<Class<?>> resolved = resolve(type, pluginRegistry);
        resolved.ifPresent(clazz -> INTERNAL_TYPES.put(type, InternalTrigger.class.isAssignableFrom(clazz)));
        return resolved.map(InternalTrigger.class::isAssignableFrom).orElse(false);
    }

    // A plugin's class is only reachable through the registry, which knows its class loader; a class shipped with Kestra is not a registered plugin.
    private static Optional<Class<?>> resolve(String type, Optional<PluginRegistry> pluginRegistry) {
        Optional<Class<?>> plugin = pluginRegistry.<Class<?>> map(registry -> registry.findClassByIdentifier(type));
        if (plugin.isPresent()) {
            return plugin;
        }
        try {
            return Optional.of(Class.forName(type, false, InternalTrigger.class.getClassLoader()));
        } catch (ClassNotFoundException | LinkageError e) {
            return Optional.empty();
        }
    }

    private static Optional<PluginRegistry> pluginRegistry() {
        try {
            return Optional.of(KestraContext.getContext().getPluginRegistry());
        } catch (IllegalStateException | NoSuchBeanException | NullPointerException e) {
            return Optional.empty();
        }
    }
}
