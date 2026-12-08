package io.kestra.scheduler.events;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import io.kestra.core.events.EmittedEvent;
import io.kestra.core.events.Event;
import io.kestra.core.events.EventCausality;
import io.kestra.core.events.EventOrigin;
import io.kestra.core.events.EventProducer;
import io.kestra.core.events.EventShareResolver;
import io.kestra.core.events.EventSources;
import io.kestra.core.events.EventTypes;
import io.kestra.core.events.SharedDelivery;
import io.kestra.core.exceptions.FlowBlockedException;
import io.kestra.core.exceptions.FlowProcessingException;
import io.kestra.core.exceptions.KestraRuntimeException;
import io.kestra.core.executor.command.Create;
import io.kestra.core.executor.command.ExecutionCommand;
import io.kestra.core.models.Label;
import io.kestra.core.models.executions.ExecutionId;
import io.kestra.core.models.executions.ExecutionTrigger;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.queues.QueueSubscriber;
import io.kestra.core.queues.VNodeDispatchQueueInterface;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.runners.configuration.ExecutionDepthConfiguration;
import io.kestra.core.services.FlowParsingService;
import io.kestra.core.services.LabelService;
import io.kestra.core.services.NamespaceService;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.ListUtils;
import io.kestra.scheduler.internals.TriggerFlowParser;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * Starts the flows whose {@link io.kestra.plugin.core.trigger.Event} trigger matches an emitted event, consuming the
 * events of the vNodes assigned to this scheduler. The execution id is derived from the event and the trigger, so a
 * redelivered event maps to the execution it already created.
 */
@Singleton
@Slf4j
public class EventRouter implements AutoCloseable {

    private final EventTriggerMetaStore eventTriggerMetaStore;
    private final EventMatcher eventMatcher;
    private final VNodeDispatchQueueInterface<EmittedEvent> emittedEventQueue;
    private final DispatchQueueInterface<ExecutionCommand> executionCommandQueue;
    private final RunContextFactory runContextFactory;
    private final FlowParsingService flowParsingService;
    private final NamespaceService namespaceService;
    private final EventShareResolver eventShareResolver;
    private final ExecutionDepthConfiguration executionDepthConfiguration;

    private boolean metaStoreStarted;
    private QueueSubscriber<EmittedEvent> subscriber;

    @Inject
    public EventRouter(EventTriggerMetaStore eventTriggerMetaStore,
        EventMatcher eventMatcher,
        VNodeDispatchQueueInterface<EmittedEvent> emittedEventQueue,
        DispatchQueueInterface<ExecutionCommand> executionCommandQueue,
        RunContextFactory runContextFactory,
        FlowParsingService flowParsingService,
        NamespaceService namespaceService,
        EventShareResolver eventShareResolver,
        ExecutionDepthConfiguration executionDepthConfiguration) {
        this.eventTriggerMetaStore = Objects.requireNonNull(eventTriggerMetaStore);
        this.eventMatcher = Objects.requireNonNull(eventMatcher);
        this.emittedEventQueue = Objects.requireNonNull(emittedEventQueue);
        this.executionCommandQueue = Objects.requireNonNull(executionCommandQueue);
        this.runContextFactory = Objects.requireNonNull(runContextFactory);
        this.flowParsingService = Objects.requireNonNull(flowParsingService);
        this.namespaceService = Objects.requireNonNull(namespaceService);
        this.eventShareResolver = Objects.requireNonNull(eventShareResolver);
        this.executionDepthConfiguration = Objects.requireNonNull(executionDepthConfiguration);
    }

    /**
     * Consumes the events of the given vNodes, replacing any previous subscription.
     *
     * @param vNodes every vNode owned by this scheduler, not only the newly assigned ones
     */
    public synchronized void onVNodesAssigned(Set<Integer> vNodes) {
        startEventTriggerMetaStore();
        closeSubscriber();
        if (vNodes.isEmpty()) {
            return;
        }
        subscriber = emittedEventQueue.subscriber(vNodes).subscribe(either ->
        {
            if (either.isRight()) {
                log.error("Unable to deserialize an emitted event: {}", either.getRight().getMessage());
            } else {
                route(either.getLeft().event());
            }
        });
    }

    /**
     * Loads the event triggers of every flow, once. Called at scheduler start so that a vNode assignment does not wait for it;
     * a failed load is retried at the next assignment.
     */
    public synchronized void startEventTriggerMetaStore() {
        if (!metaStoreStarted) {
            eventTriggerMetaStore.start();
            metaStoreStarted = true;
        }
    }

    public synchronized void onVNodesRevoked() {
        closeSubscriber();
    }

    @Override
    public synchronized void close() {
        closeSubscriber();
    }

    void route(Event event) {
        if (EventTypes.isInternal(event.type())) {
            return;
        }
        startTriggeredFlows(event);
        if (event.shareable() && event.origin() == null) {
            deliverThroughShares(event);
        }
    }

    private void deliverThroughShares(Event event) {
        for (SharedDelivery delivery : eventShareResolver.resolve(event)) {
            Event shared = delivered(event, delivery);
            if (shared.causality().depth() > executionDepthConfiguration.maxDepth()) {
                log.warn(
                    "Not delivering event '{}' to tenant '{}' through share '{}': depth {} exceeds the maximum of {}.",
                    event.id(), delivery.targetTenantId(), delivery.shareId(), shared.causality().depth(), executionDepthConfiguration.maxDepth()
                );
                continue;
            }
            startTriggeredFlows(shared);
        }
    }

    /** The event as the target tenant of the share receives it, naming nothing of the producing flow or execution. */
    static Event delivered(Event event, SharedDelivery delivery) {
        return new Event(
            IdUtils.from(IdUtils.fromParts(delivery.shareId(), event.id())),
            event.type(),
            EventSources.share(delivery.targetTenantId(), delivery.shareId()),
            event.subject(),
            event.time(),
            delivery.targetTenantId(),
            delivery.landingNamespace(),
            event.data(),
            delivery.attachments(),
            new EventProducer(null, null, null),
            new EventCausality(event.causality().correlationId(), event.id(), event.causality().depth() + 1),
            false,
            new EventOrigin(delivery.shareId(), event.tenantId())
        );
    }

    private void startTriggeredFlows(Event event) {
        for (EventTriggerMeta meta : eventTriggerMetaStore.findByType(event.tenantId(), event.type())) {
            if (!isAllowed(event, meta.tenantId(), meta.namespace())) {
                log.debug(
                    "Skipping trigger '{}' of flow '{}.{}' for event '{}': namespace '{}' does not allow it.",
                    meta.triggerId(), meta.namespace(), meta.flowId(), event.id(), event.namespace()
                );
                continue;
            }
            Optional<Create> create;
            try {
                create = eventMatcher.matches(meta, event) ? forRuntime(meta).map(runtime -> toCreate(runtime, event)) : Optional.empty();
            } catch (Exception e) {
                log.error(
                    "Unable to start flow '{}.{}' from trigger '{}' for event '{}'.",
                    meta.namespace(), meta.flowId(), meta.triggerId(), event.id(), e
                );
                continue;
            }
            if (create.isPresent()) {
                emit(create.get(), event);
            }
        }
    }

    /** Whether the producer's namespace lets a flow of that tenant and namespace receive the event, as for a Flow trigger. */
    private boolean isAllowed(Event event, String tenantId, String namespace) {
        return namespaceService.isAllowedNamespace(event.tenantId(), event.namespace(), tenantId, namespace);
    }

    /** Throws on failure, so the poll rolls back with the commands already sent for the event, and the event is redelivered. */
    private void emit(ExecutionCommand command, Event event) {
        try {
            executionCommandQueue.emit(command);
        } catch (QueueException e) {
            throw new KestraRuntimeException(
                "Cannot send the %s command for event '%s' to execution '%s'.".formatted(command.getClass().getSimpleName(), event.id(), command.executionId()),
                e
            );
        }
    }

    /**
     * Applies governance to the trigger's flow, as the scheduler does before each trigger evaluation.
     *
     * @return the governed flow and trigger, or empty when governance blocks the flow or no longer leaves the trigger enabled
     */
    private Optional<EventTriggerMeta> forRuntime(EventTriggerMeta meta) throws FlowProcessingException {
        FlowWithSource flow;
        try {
            flow = TriggerFlowParser.parseForTrigger(flowParsingService, meta.flow(), log);
        } catch (FlowBlockedException e) {
            log.warn("Flow '{}.{}' is blocked by governance, its trigger '{}' is skipped: {}", meta.namespace(), meta.flowId(), meta.triggerId(), e.getMessage());
            return Optional.empty();
        }
        if (flow.isDisabled()) {
            return Optional.empty();
        }
        return ListUtils.emptyOnNull(flow.getTriggers()).stream()
            .filter(trigger -> trigger instanceof io.kestra.plugin.core.trigger.Event event && !event.isDisabled() && meta.triggerId().equals(event.getId()))
            .map(io.kestra.plugin.core.trigger.Event.class::cast)
            .findFirst()
            .map(trigger -> new EventTriggerMeta(meta.tenantId(), meta.namespace(), meta.flowId(), meta.flowRevision(), meta.triggerId(), meta.types(), meta.when(), flow, trigger));
    }

    private Create toCreate(EventTriggerMeta meta, Event event) {
        String executionId = IdUtils.from(
            IdUtils.fromParts(event.id(), meta.tenantId(), meta.namespace(), meta.flowId(), meta.triggerId())
        );
        ExecutionTrigger trigger = ExecutionTrigger.of(
            meta.trigger(),
            io.kestra.plugin.core.trigger.Event.Output.builder().event(event.toVariables()).build()
        );
        RunContext runContext = runContextFactory.of(meta.flow(), meta.trigger());
        List<Label> labels = new ArrayList<>(LabelService.fromTrigger(runContext, meta.trigger(), Map.of("trigger", trigger.getVariables())));
        labels.add(new Label(Label.FROM, Label.FromLabel.TRIGGER.value));
        labels.add(new Label(Label.EVENT_TYPE, event.type()));

        return Create.of(new ExecutionId(meta.tenantId(), meta.namespace(), meta.flowId(), executionId, meta.flowRevision()))
            .withTrigger(trigger)
            .withLabels(labels)
            .withExecutionDepth(event.causality().depth());
    }

    private void closeSubscriber() {
        if (subscriber != null) {
            subscriber.close();
            subscriber = null;
        }
    }
}
