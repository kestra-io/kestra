package io.kestra.scheduler.events;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import io.kestra.core.events.DeliverEvent;
import io.kestra.core.events.EmittedEvent;
import io.kestra.core.events.Event;
import io.kestra.core.events.EventCausality;
import io.kestra.core.events.EventId;
import io.kestra.core.events.EventOrigin;
import io.kestra.core.events.EventProducer;
import io.kestra.core.events.EventShareResolver;
import io.kestra.core.events.EventSources;
import io.kestra.core.events.EventTypes;
import io.kestra.core.events.EventWaiter;
import io.kestra.core.events.ExternalEvents;
import io.kestra.core.events.SharedDelivery;
import io.kestra.core.events.WaiterStateStore;
import io.kestra.core.exceptions.FlowBlockedException;
import io.kestra.core.exceptions.KestraRuntimeException;
import io.kestra.core.exceptions.FlowProcessingException;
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
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.services.FlowParsingService;
import io.kestra.core.services.LabelService;
import io.kestra.core.services.NamespaceService;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.ListUtils;
import io.kestra.scheduler.internals.TriggerFlowParser;

import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * Starts the flows whose {@link io.kestra.plugin.core.trigger.Event} trigger matches an emitted event, and delivers it
 * to the WaitForEvent task runs waiting on its subject, consuming the events of the vNodes assigned to this scheduler.
 * A waiter is deleted before the event is delivered to it, so it receives at most one event.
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
    private final WaiterStateStore waiterStateStore;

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
        ExecutionDepthConfiguration executionDepthConfiguration,
        @Named("cached") WaiterStateStore waiterStateStore) {
        this.eventTriggerMetaStore = Objects.requireNonNull(eventTriggerMetaStore);
        this.eventMatcher = Objects.requireNonNull(eventMatcher);
        this.emittedEventQueue = Objects.requireNonNull(emittedEventQueue);
        this.executionCommandQueue = Objects.requireNonNull(executionCommandQueue);
        this.runContextFactory = Objects.requireNonNull(runContextFactory);
        this.flowParsingService = Objects.requireNonNull(flowParsingService);
        this.namespaceService = Objects.requireNonNull(namespaceService);
        this.eventShareResolver = Objects.requireNonNull(eventShareResolver);
        this.executionDepthConfiguration = Objects.requireNonNull(executionDepthConfiguration);
        this.waiterStateStore = Objects.requireNonNull(waiterStateStore);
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
        if (EmittedEvent.WAITER_REGISTERED.equals(event.type())) {
            register(event);
        } else if (EmittedEvent.WAITER_RELEASED.equals(event.type())) {
            release(event);
        } else if (!EventTypes.isInternal(event.type())) {
            startTriggeredFlows(event);
            deliverToWaiters(event);
            if (event.shareable() && event.origin() == null) {
                deliverThroughShares(event);
            }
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
            deliverToWaiters(shared);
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
            event.dataschema(),
            delivery.attachments(),
            new EventProducer(null, null, null),
            new EventCausality(event.causality().correlationId(), event.id(), event.causality().depth() + 1),
            false,
            new EventOrigin(delivery.shareId(), event.tenantId())
        );
    }

    private void register(Event event) {
        EventWaiter waiter;
        try {
            waiter = JacksonMapper.toMap(event.data(), EventWaiter.class);
        } catch (IllegalArgumentException e) {
            log.error("Ignoring the registration of the event waiter of task run '{}': its data cannot be read.", event.producer().taskRunId(), e);
            return;
        }
        if (!Objects.equals(waiter.tenantId(), event.tenantId())) {
            log.warn(
                "Ignoring the registration of the event waiter of task run '{}': its tenant '{}' is not the tenant '{}' of the event.",
                waiter.taskRunId(), waiter.tenantId(), event.tenantId()
            );
            return;
        }
        waiterStateStore.save(waiter);
    }

    private void release(Event event) {
        Object taskRunId = event.data().get("taskRunId");
        if (event.producer() == null || !(taskRunId instanceof String id) || !id.equals(event.producer().taskRunId())) {
            log.warn("Ignoring the release of the event waiter of task run '{}': it was not sent by that task run.", taskRunId);
            return;
        }
        waiterStateStore.delete(id);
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
                create = eventMatcher.matches(meta, event) ? forRuntime(meta).filter(runtime -> isAccepted(runtime, event)).map(runtime -> toCreate(runtime, event)) : Optional.empty();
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

    private void deliverToWaiters(Event event) {
        if (event.subject() == null) {
            return;
        }
        for (EventWaiter waiter : waiterStateStore.find(event.subject())) {
            if (!Objects.equals(waiter.tenantId(), event.tenantId())) {
                continue;
            }
            boolean failed = matchesAny(waiter.failOn(), event.type());
            if (!failed && !matchesAny(waiter.types(), event.type())) {
                continue;
            }
            if (!isAccepted(event, waiter.externalTenants())) {
                log.warn(
                    "Not delivering event '{}' to task run '{}' of execution '{}': the task does not accept events from tenant '{}'.",
                    event.id(), waiter.taskRunId(), waiter.executionId(), event.origin().tenantId()
                );
                continue;
            }
            if (!isAllowed(event, waiter.tenantId(), waiter.namespace())) {
                log.warn(
                    "Not delivering event '{}' to task run '{}' of execution '{}': namespace '{}' does not allow namespace '{}'.",
                    event.id(), waiter.taskRunId(), waiter.executionId(), event.namespace(), waiter.namespace()
                );
                continue;
            }
            emit(toDelivery(waiter, event, failed), event);
        }
    }

    private static boolean isAccepted(EventTriggerMeta meta, Event event) {
        boolean accepted = isAccepted(event, ExternalEvents.tenantsOf(meta.trigger().getOn().getExternal()));
        if (!accepted) {
            log.debug(
                "Skipping trigger '{}' of flow '{}.{}' for event '{}': it does not accept events from tenant '{}'.",
                meta.triggerId(), meta.namespace(), meta.flowId(), event.id(), event.origin().tenantId()
            );
        }
        return accepted;
    }

    /** Whether the event was emitted in the tenant receiving it, or in one of the external tenants the receiver accepts. */
    private static boolean isAccepted(Event event, List<String> externalTenants) {
        return event.origin() == null || externalTenants.stream().anyMatch(pattern -> ExternalEvents.matches(pattern, event.origin().tenantId()));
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

    private static DeliverEvent toDelivery(EventWaiter waiter, Event event, boolean failed) {
        return new DeliverEvent(
            waiter.tenantId(),
            waiter.namespace(),
            waiter.flowId(),
            waiter.executionId(),
            waiter.taskRunId(),
            event.toVariables(),
            failed,
            Instant.now(),
            EventId.create()
        );
    }

    private static boolean matchesAny(List<String> patterns, String type) {
        return patterns.stream().anyMatch(pattern -> EventTypes.matches(pattern, type));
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
