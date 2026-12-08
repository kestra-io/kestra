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
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.State;
import io.kestra.core.queues.QueueException;
import io.kestra.core.queues.VNodeDispatchQueueInterface;
import io.kestra.core.runners.WorkerTaskResult;
import io.kestra.plugin.core.event.Emit;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Singleton
public class EventPublisher {
    private final VNodeDispatchQueueInterface<EmittedEvent> emittedEventQueue;

    @Inject
    public EventPublisher(VNodeDispatchQueueInterface<EmittedEvent> emittedEventQueue) {
        this.emittedEventQueue = Objects.requireNonNull(emittedEventQueue);
    }

    public List<EmittedEvent> toEmittedEvents(Flow flow, Execution execution, WorkerTaskResult result) {
        TaskRun taskRun = result.getTaskRun();
        if (taskRun.getState().getCurrent() != State.Type.SUCCESS
            || !(flow.findTaskByTaskIdOrNull(taskRun.getTaskId()) instanceof Emit)
            || result.getOutputs() == null
            || !(result.getOutputs().get(Emit.Output.EVENTS) instanceof List<?> emitted)) {
            return List.of();
        }

        String source = EventSources.flow(execution.getTenantId(), execution.getNamespace(), execution.getFlowId());
        EventProducer producer = new EventProducer(execution.getFlowId(), execution.getId(), taskRun.getId());
        Instant now = Instant.now();

        return emitted.stream()
            .filter(Map.class::isInstance)
            .map(entry -> new EmittedEvent(toEvent((Map<?, ?>) entry, source, execution, producer, now)))
            .toList();
    }

    public void publish(List<EmittedEvent> events) throws QueueException {
        for (EmittedEvent event : events) {
            emittedEventQueue.emit(event);
        }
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
            attachments,
            producer,
            new EventCausality((String) emitted.get("correlationId"), (String) emitted.get("causationId"), depth),
            Boolean.TRUE.equals(emitted.get("shareable")),
            null
        );
    }
}
