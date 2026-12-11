package io.kestra.controller.grpc.services;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

import io.kestra.core.exceptions.DeserializationException;
import io.kestra.core.executor.command.ExecutionCommand;
import io.kestra.core.executor.command.RestartWorkingDirectory;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.queues.KeyedDispatchQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.queues.QueueSubscriber;
import io.kestra.core.runners.WorkerJobEvent;
import io.kestra.core.runners.WorkerJobEvent.StickyRouting;
import io.kestra.core.runners.WorkerOperation;
import io.kestra.core.runners.WorkerTask;
import io.kestra.core.server.ServerConfig;
import io.kestra.core.server.ServiceLivenessStore;
import io.kestra.core.utils.Disposable;
import io.kestra.core.utils.Either;
import io.kestra.core.vnodes.ControllerVNodesAssignmentChannel;
import io.kestra.core.vnodes.VNodesAssigner;
import io.kestra.core.vnodes.internals.DefaultVNodesAssigner;
import io.kestra.core.worker.StickyWorkerRouting;
import io.kestra.core.worker.StickyWorkerRouting.WorkerLocation;

import io.micronaut.context.annotation.Requires;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * Subscribes this controller to the vNodes the liveness coordinator assigns it, and dispatches the sticky jobs received
 * on them, forwarding the ones whose worker is held by another controller.
 */
@Singleton
@Slf4j
@Requires(beans = ServiceLivenessStore.class)
public class StickyJobVNodeSubscriber implements WorkerLifecycleListener {

    private final KeyedDispatchQueueInterface<WorkerJobEvent> workerJobEventQueue;
    private final DispatchQueueInterface<ExecutionCommand> executionCommandQueue;
    private final StickyWorkerRouting routing;
    private final Duration maxWorkerUnknownDuration;
    private final DefaultVNodesAssigner vNodesAssigner;
    private final Map<Integer, QueueSubscriber<WorkerJobEvent>> subscribers = new ConcurrentHashMap<>();
    private final Map<Integer, BusyWorker> pausedVNodes = new ConcurrentHashMap<>();

    private volatile WorkerJobDispatcher dispatcher;
    private volatile Disposable assignment;

    @Inject
    public StickyJobVNodeSubscriber(KeyedDispatchQueueInterface<WorkerJobEvent> workerJobEventQueue,
        DispatchQueueInterface<ExecutionCommand> executionCommandQueue,
        StickyWorkerRouting routing,
        ControllerVNodesAssignmentChannel channel,
        ServerConfig serverConfig) {
        this.workerJobEventQueue = workerJobEventQueue;
        this.executionCommandQueue = executionCommandQueue;
        this.routing = routing;
        // by then the liveness coordinator has declared a worker lost, so a running worker no controller holds reveals a routing bug
        this.maxWorkerUnknownDuration = serverConfig.liveness().timeout().plus(serverConfig.liveness().interval()).multipliedBy(2);
        this.vNodesAssigner = new DefaultVNodesAssigner(channel);
    }

    @Override
    public void init(WorkerJobDispatcher dispatcher) {
        this.dispatcher = dispatcher;
        vNodesAssigner.start();
    }

    /**
     * Joins the vNodes assignment as the given controller.
     */
    public void start(String controllerId) {
        assignment = vNodesAssigner.subscribe(controllerId, new VNodesAssigner.VNodeAssignmentListener() {
            @Override
            public void onVNodesRevoked() {
                unsubscribeAll();
            }

            @Override
            public void onVNodesAssigned(Set<Integer> vNodes) {
                vNodes.forEach(vNode -> subscribers.computeIfAbsent(vNode, StickyJobVNodeSubscriber.this::subscribe));
                log.info("Subscribed to vNodes {} for sticky jobs", new TreeSet<>(vNodes));
            }
        });
    }

    @Override
    public void onWorkerCapacityChanged(WorkerStreamContext<?> context) {
        resumeVNodesWaitingFor(context.getWorkerId());
    }

    @Override
    public void onWorkerUnregistered(WorkerStreamContext<?> context) {
        resumeVNodesWaitingFor(context.getWorkerId());
    }

    // a worker that left the Worker Queue never frees a permit for it, so the job is let through for the dispatcher to fail it
    @Override
    public void onWorkerSubscriptionsChanged(WorkerStreamContext<?> context, Set<String> added, Set<String> removed) {
        pausedVNodes.forEach((vNode, busyWorker) ->
        {
            if (busyWorker.workerId().equals(context.getWorkerId()) && busyWorker.workerQueueId() != null && removed.contains(busyWorker.workerQueueId()) && pausedVNodes.remove(vNode, busyWorker)) {
                resume(vNode);
            }
        });
    }

    /**
     * @return the vNodes this controller is assigned, published with its liveness.
     */
    public Set<Integer> assignedVNodes() {
        return Set.copyOf(subscribers.keySet());
    }

    private QueueSubscriber<WorkerJobEvent> subscribe(int vNode) {
        QueueSubscriber<WorkerJobEvent> subscriber = workerJobEventQueue.subscriber(StickyWorkerRouting.routingKey(vNode));
        subscriber.subscribe(either -> handle(vNode, either));
        log.debug("Subscribed to vNode {} for sticky jobs", vNode);
        return subscriber;
    }

    private void handle(int vNode, Either<WorkerJobEvent, DeserializationException> either) {
        if (either.isRight()) {
            log.error("Deserialization error for a sticky job: {}", either.getRight().getMessage());
            dispatcher.handleDeserializationError(either.getRight());
            return;
        }
        WorkerJobEvent event = either.getLeft();
        switch (dispatcher.dispatchSticky(event)) {
            case WORKER_BUSY -> pause(vNode, new BusyWorker(event.stickyRouting().workerId(), event.workerQueueId()));
            case WORKER_NOT_CONNECTED -> forward(event);
            case HANDLED -> {
            }
        }
    }

    private void pause(int vNode, BusyWorker busyWorker) {
        QueueSubscriber<WorkerJobEvent> subscriber = subscribers.get(vNode);
        if (subscriber == null) {
            return;
        }
        // paused before being recorded, so a resume can never run before the pause it undoes
        subscriber.pause();
        pausedVNodes.put(vNode, busyWorker);
        log.debug("Paused vNode {} until worker '{}' has a free permit", vNode, busyWorker.workerId());
        // the permit may have been freed before the vNode was recorded, and then no other notification comes
        resumeIfFree(vNode);
    }

    private void resumeVNodesWaitingFor(String workerId) {
        pausedVNodes.forEach((vNode, busyWorker) ->
        {
            if (busyWorker.workerId().equals(workerId)) {
                resumeIfFree(vNode);
            }
        });
    }

    private void resumeIfFree(int vNode) {
        BusyWorker busyWorker = pausedVNodes.get(vNode);
        if (busyWorker == null || dispatcher.isWorkerBusy(busyWorker.workerId(), busyWorker.workerQueueId()) || !pausedVNodes.remove(vNode, busyWorker)) {
            return;
        }
        resume(vNode);
    }

    private void resume(int vNode) {
        QueueSubscriber<WorkerJobEvent> subscriber = subscribers.get(vNode);
        if (subscriber != null) {
            subscriber.resume();
            log.debug("Resumed vNode {}", vNode);
        }
    }

    private void forward(WorkerJobEvent event) {
        StickyRouting stickyRouting = event.stickyRouting();
        try {
            switch (routing.locate(stickyRouting.workerId())) {
                // stale liveness props can still point at this vNode, which does not have the worker
                case WorkerLocation.Held held when held.routingKey().equals(stickyRouting.vNodeRoutingKey()) -> retryOrFail(event);
                case WorkerLocation.Held held -> emit(event.withStickyRouting(stickyRouting.workerFound(held.routingKey())));
                case WorkerLocation.Unknown unknown -> retryOrFail(event);
                case WorkerLocation.Lost lost when event.job() instanceof WorkerOperation -> dispatcher.failSticky(event);
                case WorkerLocation.Lost lost -> restartWorkingDirectory(event);
            }
        } catch (QueueException e) {
            log.error("Failed to forward the sticky job {}: {}", event.job().uid(), e.getMessage(), e);
            // the job was consumed and no lease holds it, so failing it is the only way it does not hang
            dispatcher.failSticky(event);
        }
    }

    private void restartWorkingDirectory(WorkerJobEvent event) throws QueueException {
        if (!(event.job() instanceof WorkerTask workerTask) || workerTask.getWorkingDirectoryId() == null) {
            return;
        }
        log.warn("The worker '{}' of the job {} is no longer running, its WorkingDirectory runs again.", event.stickyRouting().workerId(), event.job().uid());
        executionCommandQueue.emit(RestartWorkingDirectory.from(workerTask.getTaskRun(), workerTask.getWorkingDirectoryId()));
    }

    private void retryOrFail(WorkerJobEvent event) throws QueueException {
        StickyRouting stickyRouting = event.stickyRouting().workerUnknown(Instant.now());
        if (stickyRouting.workerUnknownSince().plus(maxWorkerUnknownDuration).isAfter(Instant.now())) {
            emit(event.withStickyRouting(stickyRouting));
            return;
        }
        log.error(
            "Failing the job {}: its worker '{}' is running but no controller has held it since {}.",
            event.job().uid(), stickyRouting.workerId(), stickyRouting.workerUnknownSince()
        );
        dispatcher.failSticky(event);
    }

    private void emit(WorkerJobEvent event) throws QueueException {
        workerJobEventQueue.emit(event.key(), event);
    }

    private void unsubscribeAll() {
        Set<Integer> vNodes = new TreeSet<>(subscribers.keySet());
        if (vNodes.isEmpty()) {
            return;
        }
        vNodes.forEach(vNode -> closeQuietly(vNode, subscribers.remove(vNode)));
        log.info("Unsubscribed from vNodes {} for sticky jobs", vNodes);
    }

    private void closeQuietly(int vNode, QueueSubscriber<WorkerJobEvent> subscriber) {
        try {
            subscriber.close();
            log.debug("Unsubscribed from vNode {} for sticky jobs", vNode);
        } catch (Exception e) {
            log.warn("Error closing the subscription to vNode {}: {}", vNode, e.getMessage());
        } finally {
            // after the close, so a pause racing the revocation cannot leave an entry behind
            pausedVNodes.remove(vNode);
        }
    }

    @PreDestroy
    public void close() {
        if (assignment != null) {
            assignment.dispose();
        }
        vNodesAssigner.stop();
        unsubscribeAll();
        pausedVNodes.clear();
    }

    private record BusyWorker(String workerId, String workerQueueId) {
    }
}
