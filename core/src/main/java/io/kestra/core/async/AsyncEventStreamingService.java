package io.kestra.core.async;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.kestra.core.exceptions.DeserializationException;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.QueueSubscriber;
import io.kestra.core.utils.Either;
import io.kestra.core.utils.MapUtils;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.FluxSink;

/**
 * Fan-out service for {@link AsyncOperationProcessedEvent}.
 * <p>
 * Controllers performing blocking single-action APIs register a subscriber keyed by
 * {@code (operationId, itemId)} before emitting the domain event; the service dispatches
 * the incoming processed events to the matching subscriber and completes the sink on the first
 * terminal one. An operation subscriber receives the events of every item of an operation and is
 * never completed by the service.
 * <p>
 * Mirrors {@link io.kestra.core.services.ExecutionStreamingService}: subscribers are held in a nested
 * {@link ConcurrentHashMap} guarded by a single lock for add/remove atomicity.
 */
@Slf4j
@Singleton
public class AsyncEventStreamingService {
    private final Map<String, Map<String, FluxSink<AsyncOperationProcessedEvent>>> subscribers = new ConcurrentHashMap<>();
    private final Map<String, Map<String, FluxSink<AsyncOperationProcessedEvent>>> operationSubscribers = new ConcurrentHashMap<>();
    private final Object subscriberLock = new Object();

    private final BroadcastQueueInterface<AsyncOperationProcessedEvent> asyncOperationQueue;

    private QueueSubscriber<AsyncOperationProcessedEvent> queueSubscriber;

    @Inject
    public AsyncEventStreamingService(BroadcastQueueInterface<AsyncOperationProcessedEvent> asyncOperationQueue) {
        this.asyncOperationQueue = asyncOperationQueue;
    }

    @PostConstruct
    void startQueueConsumer() {
        // In batch so that a broker delivering one message per acknowledgement (AMQP) does not cap the rate (kestra-ee#13087).
        this.queueSubscriber = asyncOperationQueue.subscriber().subscribeBatch(batch -> batch.forEach(this::dispatch));
    }

    private void dispatch(Either<AsyncOperationProcessedEvent, DeserializationException> either) {
        if (either.isRight()) {
            log.error("Unable to deserialize AsyncOperationProcessedEvent: {}", either.getRight().getMessage());
            return;
        }

        if (subscribers.isEmpty() && operationSubscribers.isEmpty()) {
            return;
        }

        AsyncOperationProcessedEvent event = either.getLeft();
        dispatchToItem(event);
        dispatchToOperation(event);
    }

    private void dispatchToItem(AsyncOperationProcessedEvent event) {
        Map<String, FluxSink<AsyncOperationProcessedEvent>> itemSubscribers = subscribers.get(event.operationId());
        if (MapUtils.isEmpty(itemSubscribers)) {
            return;
        }

        FluxSink<AsyncOperationProcessedEvent> sink = itemSubscribers.get(event.itemId());
        if (sink == null) {
            return;
        }

        try {
            sink.next(event);
            if (event.outcome().isTerminal()) {
                sink.complete();
            }
        } catch (Exception e) {
            log.error(
                "Error dispatching AsyncOperationProcessedEvent for op {} item {}",
                event.operationId(), event.itemId(), e
            );
            sink.error(e);
        }
    }

    private void dispatchToOperation(AsyncOperationProcessedEvent event) {
        Map<String, FluxSink<AsyncOperationProcessedEvent>> sinks = operationSubscribers.get(event.operationId());
        if (MapUtils.isEmpty(sinks)) {
            return;
        }

        sinks.forEach((subscriberId, sink) ->
        {
            try {
                sink.next(event);
            } catch (Exception e) {
                log.error("Error dispatching AsyncOperationProcessedEvent for op {} to subscriber {}", event.operationId(), subscriberId, e);
                sink.error(e);
            }
        });
    }

    /**
     * Register a subscriber for a specific {@code (operationId, itemId)} pair.
     * The sink receives the item's events and completes after the first terminal one.
     * All subscribers must ensure to call {@link #unregisterSubscriber(String, String)} to avoid any memory leak.
     */
    public void registerSubscriber(String operationId, String itemId, FluxSink<AsyncOperationProcessedEvent> sink) {
        // it needs to be synchronized as we get and remove if empty, so we must be sure that nobody else is adding a new one in-between
        synchronized (subscriberLock) {
            subscribers.computeIfAbsent(operationId, k -> new ConcurrentHashMap<>())
                .put(itemId, sink);
        }
    }

    /**
     * Unregister a subscriber.
     * This is advised to do it in a finally block to be sure to free resources.
     */
    public void unregisterSubscriber(String operationId, String itemId) {
        // it needs to be synchronized as we get and remove if empty, so we must be sure that nobody else is adding a new one in-between
        synchronized (subscriberLock) {
            Map<String, FluxSink<AsyncOperationProcessedEvent>> operationSubscribers = subscribers.get(operationId);
            if (operationSubscribers != null) {
                operationSubscribers.remove(itemId);
                if (operationSubscribers.isEmpty()) {
                    subscribers.remove(operationId);
                }
            }
        }
    }

    /**
     * Register a subscriber for every item of {@code operationId}. The sink is never completed by
     * this service, so the caller decides when it has heard enough and must then call
     * {@link #unregisterOperationSubscriber(String, String)}.
     */
    public void registerOperationSubscriber(String operationId, String subscriberId, FluxSink<AsyncOperationProcessedEvent> sink) {
        synchronized (subscriberLock) {
            operationSubscribers.computeIfAbsent(operationId, k -> new ConcurrentHashMap<>())
                .put(subscriberId, sink);
        }
    }

    public void unregisterOperationSubscriber(String operationId, String subscriberId) {
        synchronized (subscriberLock) {
            Map<String, FluxSink<AsyncOperationProcessedEvent>> sinks = operationSubscribers.get(operationId);
            if (sinks != null) {
                sinks.remove(subscriberId);
                if (sinks.isEmpty()) {
                    operationSubscribers.remove(operationId);
                }
            }
        }
    }

    @PreDestroy
    void shutdown() {
        if (queueSubscriber != null) {
            queueSubscriber.close();
        }
    }
}
