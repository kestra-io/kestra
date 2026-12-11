package io.kestra.core.operations;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

import io.kestra.core.exceptions.KestraRuntimeException;
import io.kestra.core.queues.KeyedDispatchQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.runners.WorkerJobEvent;
import io.kestra.core.runners.WorkerOperation;
import io.kestra.core.worker.StickyWorkerRouting;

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
    private final Duration defaultTimeout;
    private final Duration maxTimeout;

    @Inject
    public WorkerOperationService(KeyedDispatchQueueInterface<WorkerJobEvent> workerJobEventQueue,
        StickyWorkerRouting stickyWorkerRouting,
        WorkerOperationConfig config) {
        this.workerJobEventQueue = Objects.requireNonNull(workerJobEventQueue);
        this.stickyWorkerRouting = Objects.requireNonNull(stickyWorkerRouting);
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
     * Sends the operation to a worker.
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
        try {
            if (request.workerId() != null) {
                WorkerJobEvent event = stickyWorkerRouting.route(job, request.workerQueueId(), request.workerId());
                workerJobEventQueue.emit(event.key(), event);
            } else {
                workerJobEventQueue.emit(request.workerQueueId(), WorkerJobEvent.of(job, request.workerQueueId()));
            }
        } catch (QueueException e) {
            throw new KestraRuntimeException("Unable to submit the operation '%s' of type '%s'.".formatted(operationId, request.operation().type()), e);
        }
    }

    /**
     * @param workerQueueId the Worker Queue to run on, or {@code null} for the default one.
     * @param workerId the one worker that must run the operation, or {@code null} for any worker of the queue.
     * @param expiresAt the instant by which the worker must have answered, {@code timeout} after the request by default.
     */
    public record Request(
        OperationScope scope,
        UntypedOperation operation,
        Duration timeout,
        @Nullable String workerQueueId,
        @Nullable String workerId,
        Instant expiresAt) {

        public Request {
            Objects.requireNonNull(scope, "scope must not be null");
            Objects.requireNonNull(operation, "operation must not be null");
            Objects.requireNonNull(timeout, "timeout must not be null");
            Objects.requireNonNull(expiresAt, "expiresAt must not be null");
        }

        public Request(OperationScope scope, UntypedOperation operation, Duration timeout, @Nullable String workerQueueId, @Nullable String workerId) {
            this(scope, operation, timeout, workerQueueId, workerId, Instant.now().plus(Objects.requireNonNull(timeout, "timeout must not be null")));
        }
    }
}
