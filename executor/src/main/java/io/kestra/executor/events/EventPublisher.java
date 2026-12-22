package io.kestra.executor.events;

import java.net.URI;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import io.kestra.core.events.EmittedEvent;
import io.kestra.core.events.Event;
import io.kestra.core.events.EventCausality;
import io.kestra.core.events.EventProducer;
import io.kestra.core.events.EventSources;
import io.kestra.core.events.EventTypes;
import io.kestra.core.events.EventWaiter;
import io.kestra.core.events.ExternalEvents;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.State;
import io.kestra.core.queues.QueueException;
import io.kestra.core.queues.VNodeDispatchQueueInterface;
import io.kestra.core.runners.WorkerTaskResult;
import io.kestra.core.scheduler.SchedulerConfiguration;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.vnodes.VNodes;
import io.kestra.plugin.core.event.Emit;
import io.kestra.plugin.core.event.WaitForEvent;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

@Singleton
@Slf4j
public class EventPublisher {
    private final VNodeDispatchQueueInterface<EmittedEvent> emittedEventQueue;
    private final SchedulerConfiguration schedulerConfiguration;

    @Inject
    public EventPublisher(VNodeDispatchQueueInterface<EmittedEvent> emittedEventQueue, SchedulerConfiguration schedulerConfiguration) {
        this.emittedEventQueue = Objects.requireNonNull(emittedEventQueue);
        this.schedulerConfiguration = Objects.requireNonNull(schedulerConfiguration);
    }

    public List<EmittedEvent> toEmittedEvents(Flow flow, Execution execution, WorkerTaskResult result) {
        TaskRun taskRun = result.getTaskRun();
        if (
            taskRun.getState().getCurrent() != State.Type.SUCCESS
                || !(flow.findTaskByTaskIdOrNull(taskRun.getTaskId()) instanceof Emit)
                || result.getOutputs() == null
                || !(result.getOutputs().get(Emit.Output.EVENTS) instanceof List<?> emitted)
        ) {
            return List.of();
        }

        String source = source(execution);
        EventProducer producer = new EventProducer(execution.getFlowId(), execution.getId(), taskRun.getId());
        Instant now = Instant.now();

        return emitted.stream()
            .filter(Map.class::isInstance)
            .map(entry -> toEvent((Map<?, ?>) entry, source, execution, producer, now))
            .filter(event -> isPublishable(event, execution))
            .map(EmittedEvent::new)
            .toList();
    }

    public void publish(List<EmittedEvent> events) throws QueueException {
        for (EmittedEvent event : events) {
            emittedEventQueue.emit(event);
        }
    }

    public void publishWaiterRegistered(Execution execution, TaskRun taskRun, WaitForEvent waitForEvent, String subject) throws QueueException {
        EventWaiter waiter = new EventWaiter(
            execution.getTenantId(),
            execution.getNamespace(),
            execution.getFlowId(),
            execution.getId(),
            taskRun.getId(),
            subject,
            waitForEvent.getOn().getTypes(),
            waitForEvent.getOn().getFailOn(),
            ExternalEvents.tenantsOf(waitForEvent.getOn().getExternal()),
            VNodes.computeVNode(schedulerConfiguration.vnodes(), subject)
        );
        emittedEventQueue.emit(waiterEvent(execution, taskRun, EmittedEvent.WAITER_REGISTERED, "_registered", subject, JacksonMapper.toMap(waiter)));
    }

    public void publishWaiterReleased(Execution execution, TaskRun taskRun, String subject) throws QueueException {
        emittedEventQueue.emit(waiterEvent(execution, taskRun, EmittedEvent.WAITER_RELEASED, "_released", subject, Map.of("taskRunId", taskRun.getId())));
    }

    private static EmittedEvent waiterEvent(Execution execution, TaskRun taskRun, String type, String idSuffix, String subject, Map<String, Object> data) {
        return new EmittedEvent(
            new Event(
                IdUtils.from(taskRun.getId() + idSuffix),
                type,
                source(execution),
                subject,
                Instant.now(),
                execution.getTenantId(),
                execution.getNamespace(),
                data,
                null,
                Map.of(),
                new EventProducer(execution.getFlowId(), execution.getId(), taskRun.getId()),
                new EventCausality(subject, null, 0),
                false,
                null
            )
        );
    }

    private static boolean isPublishable(Event event, Execution execution) {
        if (EventTypes.isReserved(event.type())) {
            log.warn("Dropping event '{}' of execution '{}': its type '{}' is reserved for Kestra.", event.id(), execution.getId(), event.type());
            return false;
        }
        if (event.subject() != null && event.subject().length() > Event.MAX_SUBJECT_LENGTH) {
            log.warn("Dropping event '{}' of execution '{}': its subject is {} characters long, more than the limit of {}.", event.id(), execution.getId(), event.subject().length(), Event.MAX_SUBJECT_LENGTH);
            return false;
        }
        return true;
    }

    private static String source(Execution execution) {
        return EventSources.flow(execution.getTenantId(), execution.getNamespace(), execution.getFlowId());
    }

    @SuppressWarnings("unchecked")
    private static Event toEvent(Map<?, ?> emitted, String source, Execution execution, EventProducer producer, Instant time) {
        Map<String, URI> attachments = new LinkedHashMap<>();
        if (emitted.get("attachments") instanceof Map<?, ?> uris) {
            uris.forEach((name, uri) -> attachments.put((String) name, URI.create(uri.toString())));
        }
        Map<String, Object> data = emitted.get("data") instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
        int depth = emitted.get("depth") instanceof Number number ? number.intValue() : 0;

        return new Event(
            (String) emitted.get("id"),
            (String) emitted.get("type"),
            source,
            (String) emitted.get("subject"),
            time,
            execution.getTenantId(),
            execution.getNamespace(),
            data,
            emitted.get("dataschema") instanceof String dataschema ? URI.create(dataschema) : null,
            attachments,
            producer,
            new EventCausality((String) emitted.get("correlationId"), (String) emitted.get("causationId"), depth),
            Boolean.TRUE.equals(emitted.get("shareable")),
            null
        );
    }
}
