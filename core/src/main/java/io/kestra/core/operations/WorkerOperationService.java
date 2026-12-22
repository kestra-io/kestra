package io.kestra.core.operations;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

import io.kestra.core.async.AsyncOperationService;
import io.kestra.core.exceptions.KestraRuntimeException;
import io.kestra.core.exceptions.NoMatchingWorkerQueueException;
import io.kestra.core.models.tasks.WorkerSelector;
import io.kestra.core.queues.KeyedDispatchQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.runners.WorkerJobEvent;
import io.kestra.core.runners.WorkerOperation;
import io.kestra.core.runners.WorkerQueueRouting;
import io.kestra.core.services.WorkerQueueService;
import io.kestra.core.worker.StickyWorkerRouting;
import io.kestra.core.worker.WorkerQueues;

import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Sends an operation to a worker without waiting for it: its progress and how it ended are published as async
 * operation events under its operation id. The platform never retries an operation: when no answer comes, the caller
 * decides whether to submit it again.
 */
@Singleton
public class WorkerOperationService {
    /**
     * How long after {@link Request#expiresAt()} the answer of a worker may still arrive, so that an operation is only
     * read as expired once it can no longer end.
     */
    public static final Duration EXPIRY_GRACE = Duration.ofSeconds(5);

    private final KeyedDispatchQueueInterface<WorkerJobEvent> workerJobEventQueue;
    private final StickyWorkerRouting stickyWorkerRouting;
    private final AsyncOperationService asyncOperationService;
    private final WorkerQueueService workerQueueService;
    private final Duration defaultTimeout;
    private final Duration maxTimeout;

    @Inject
    public WorkerOperationService(KeyedDispatchQueueInterface<WorkerJobEvent> workerJobEventQueue,
        StickyWorkerRouting stickyWorkerRouting,
        AsyncOperationService asyncOperationService,
        WorkerQueueService workerQueueService,
        WorkerOperationConfig config) {
        this.workerJobEventQueue = Objects.requireNonNull(workerJobEventQueue);
        this.stickyWorkerRouting = Objects.requireNonNull(stickyWorkerRouting);
        this.asyncOperationService = Objects.requireNonNull(asyncOperationService);
        this.workerQueueService = Objects.requireNonNull(workerQueueService);
        this.defaultTimeout = Objects.requireNonNull(config.defaultTimeout());
        this.maxTimeout = Objects.requireNonNull(config.maxTimeout());
    }

    /**
     * @param requested how long the operation may run, or {@code null} for the default timeout.
     * @return the timeout the operation runs with.
     * @throws IllegalArgumentException when the timeout is not positive or exceeds the maximum.
     */
    public Duration timeout(@Nullable Duration requested) {
        Duration timeout = requested == null ? defaultTimeout : requested;
        if (timeout.isNegative() || timeout.isZero() || timeout.compareTo(maxTimeout) > 0) {
            throw new IllegalArgumentException("The timeout of an operation must be positive and at most %s.".formatted(maxTimeout));
        }
        return timeout;
    }

    /**
     * Sends the operation to a worker. When no worker can run it, it ends at once as {@link OperationResult.Failed}.
     *
     * @throws IllegalArgumentException when its timeout is not positive or exceeds the maximum.
     * @throws KestraRuntimeException when the operation cannot be submitted.
     */
    public void submit(String operationId, Request request) {
        timeout(request.timeout());
        WorkerOperation job = WorkerOperation.builder()
            .operationId(operationId)
            .scope(request.scope())
            .operation(request.operation())
            .timeout(request.timeout())
            .expiresAt(request.expiresAt())
            .build();
        Optional<WorkerQueueRouting> routing;
        try {
            routing = workerQueueService.resolveWorkerQueueForOperation(request.scope(), request.workerSelector());
        } catch (NoMatchingWorkerQueueException e) {
            failWithoutWorker(job, e.getMessage());
            return;
        }
        if (routing.filter(WorkerOperationService::hasNoWorker).isPresent()) {
            failWithoutWorker(job, "No workers are available for %s.".formatted(WorkerQueues.forLog(routing.get().tags(), routing.get().workerQueueId())));
            return;
        }
        String workerQueueId = routing.map(WorkerQueueRouting::workerQueueId).map(WorkerQueues::toDispatchKey).orElse(null);
        try {
            if (request.workerId() != null) {
                WorkerJobEvent event = stickyWorkerRouting.route(job, workerQueueId, request.workerId());
                workerJobEventQueue.emit(event.key(), event);
            } else {
                workerJobEventQueue.emit(workerQueueId, WorkerJobEvent.of(job, workerQueueId));
            }
        } catch (QueueException e) {
            throw new KestraRuntimeException("Unable to submit the operation '%s' of type '%s'.".formatted(operationId, request.operation().type()), e);
        }
    }

    private static boolean hasNoWorker(WorkerQueueRouting routing) {
        return routing.disposition() == WorkerQueueRouting.Disposition.FAIL || routing.disposition() == WorkerQueueRouting.Disposition.CANCEL;
    }

    private void failWithoutWorker(WorkerOperation job, String message) {
        asyncOperationService.failOperation(job.getOperationId(), job.getScope(), OperationError.Code.NO_WORKER_AVAILABLE, message);
    }

    /**
     * @param workerSelector the tags routing the operation to a Worker Queue, as for a task, or {@code null} for the
     *        defaults of its scope.
     * @param workerId the one worker that must run the operation, or {@code null} for any worker of the queue.
     * @param expiresAt the instant by which the worker must have answered, {@code timeout} after the request by default.
     */
    public record Request(
        OperationScope scope,
        UntypedOperation operation,
        Duration timeout,
        @Nullable WorkerSelector workerSelector,
        @Nullable String workerId,
        Instant expiresAt) {

        public Request {
            Objects.requireNonNull(scope, "scope must not be null");
            Objects.requireNonNull(operation, "operation must not be null");
            Objects.requireNonNull(timeout, "timeout must not be null");
            Objects.requireNonNull(expiresAt, "expiresAt must not be null");
        }

        public Request(OperationScope scope, UntypedOperation operation, Duration timeout, @Nullable WorkerSelector workerSelector, @Nullable String workerId) {
            this(scope, operation, timeout, workerSelector, workerId, Instant.now().plus(Objects.requireNonNull(timeout, "timeout must not be null")));
        }
    }
}
