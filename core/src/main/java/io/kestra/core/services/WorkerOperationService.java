package io.kestra.core.services;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import io.kestra.core.async.AsyncOperationProcessedEvent;
import io.kestra.core.async.AsyncOperationService;
import io.kestra.core.exceptions.KestraRuntimeException;
import io.kestra.core.exceptions.NoMatchingWorkerQueueException;
import io.kestra.core.models.operations.OperationError;
import io.kestra.core.models.operations.OperationResult;
import io.kestra.core.models.operations.OperationScope;
import io.kestra.core.models.operations.UntypedOperation;
import io.kestra.core.models.operations.UntypedOutput;
import io.kestra.core.models.tasks.WorkerSelector;
import io.kestra.core.queues.KeyedDispatchQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.runners.WorkerJobEvent;
import io.kestra.core.runners.WorkerOperation;
import io.kestra.core.runners.WorkerQueueRouting;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.worker.StickyWorkerRouting;
import io.kestra.core.worker.WorkerQueues;
import io.kestra.core.worker.models.WorkerOperationResult;

import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Sends an operation to a worker, then waits for how it ends or leaves it running in the background. The platform
 * never retries an operation: when no answer comes, the caller decides whether to submit it again.
 */
@Singleton
public class WorkerOperationService {
    static final Duration EXPIRY_GRACE = Duration.ofSeconds(5);

    private final KeyedDispatchQueueInterface<WorkerJobEvent> workerJobEventQueue;
    private final AsyncOperationWaiter asyncOperationWaiter;
    private final StickyWorkerRouting stickyWorkerRouting;
    private final AsyncOperationService asyncOperationService;
    private final WorkerQueueService workerQueueService;

    @Inject
    public WorkerOperationService(KeyedDispatchQueueInterface<WorkerJobEvent> workerJobEventQueue,
        AsyncOperationWaiter asyncOperationWaiter,
        StickyWorkerRouting stickyWorkerRouting,
        AsyncOperationService asyncOperationService,
        WorkerQueueService workerQueueService) {
        this.workerJobEventQueue = Objects.requireNonNull(workerJobEventQueue);
        this.asyncOperationWaiter = Objects.requireNonNull(asyncOperationWaiter);
        this.stickyWorkerRouting = Objects.requireNonNull(stickyWorkerRouting);
        this.asyncOperationService = Objects.requireNonNull(asyncOperationService);
        this.workerQueueService = Objects.requireNonNull(workerQueueService);
    }

    /**
     * Submits the operation, then completes with how it ended: {@link OperationResult.Expired} when no worker answered
     * within the timeout plus a grace period.
     */
    public Mono<OperationResult<UntypedOutput>> submit(Request request) {
        return submit(IdUtils.create(), request);
    }

    private Mono<OperationResult<UntypedOutput>> submit(String operationId, Request request) {
        Duration wait = request.timeout().plus(EXPIRY_GRACE);
        Instant expiresAt = Instant.now().plus(wait);
        return asyncOperationWaiter.submitOperation(operationId, () -> emit(request, operationId, expiresAt), wait)
            .map(WorkerOperationService::resultOf)
            .onErrorResume(TimeoutException.class, e -> Mono.just(new OperationResult.Expired<>(expiresAt)));
    }

    /**
     * Submits the operation without waiting for it: its progress and how it ended are published as async operation
     * events under {@code operationId}, an {@link OperationResult.Expired} one included when no worker answered.
     * <p>
     * The expiry is only published while this instance runs.
     *
     * @throws KestraRuntimeException when the operation cannot be submitted.
     */
    public void submitInBackground(String operationId, Request request) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        submit(operationId, request)
            .filter(OperationResult.Expired.class::isInstance)
            .flatMap(expired -> Mono.<Void> fromRunnable(
                () -> asyncOperationService.emit(WorkerOperationResult.ended(operationId, request.scope(), expired).toEvent())
            ).subscribeOn(Schedulers.boundedElastic()))
            .subscribe(_ -> {}, failure::set);
        if (failure.get() instanceof KestraRuntimeException e) {
            throw e;
        }
    }

    /**
     * Blocking variant of {@link #submit(Request)}.
     */
    public OperationResult<UntypedOutput> submitAndWait(Request request) {
        return submit(request).block();
    }

    private void emit(Request request, String operationId, Instant expiresAt) {
        WorkerOperation job = WorkerOperation.builder()
            .operationId(operationId)
            .scope(request.scope())
            .operation(request.operation())
            .timeout(request.timeout())
            .expiresAt(expiresAt)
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
        OperationResult<UntypedOutput> failed = new OperationResult.Failed<>(new OperationError(OperationError.Code.NO_WORKER_AVAILABLE, message));
        asyncOperationService.emit(WorkerOperationResult.ended(job.getOperationId(), job.getScope(), failed).toEvent());
    }

    private static OperationResult<UntypedOutput> resultOf(AsyncOperationProcessedEvent event) {
        if (event.result() != null) {
            return event.result();
        }
        return new OperationResult.Failed<>(new OperationError(OperationError.Code.UNKNOWN, event.error()));
    }

    /**
     * @param workerSelector the tags routing the operation to a Worker Queue, as for a task, or {@code null} for the
     *        defaults of its scope.
     * @param workerId the one worker that must run the operation, or {@code null} for any worker of the queue.
     */
    public record Request(
        OperationScope scope,
        UntypedOperation operation,
        Duration timeout,
        @Nullable WorkerSelector workerSelector,
        @Nullable String workerId) {

        public Request {
            Objects.requireNonNull(scope, "scope must not be null");
            Objects.requireNonNull(operation, "operation must not be null");
            Objects.requireNonNull(timeout, "timeout must not be null");
        }
    }
}
