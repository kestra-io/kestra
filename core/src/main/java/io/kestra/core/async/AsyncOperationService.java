package io.kestra.core.async;

import java.time.Instant;
import java.util.Objects;

import io.kestra.core.operations.OperationError;
import io.kestra.core.operations.OperationResult;
import io.kestra.core.operations.OperationScope;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.MessageTooBigException;
import io.kestra.core.queues.QueueException;
import io.kestra.core.worker.models.WorkerOperationResult;

import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * Emits {@link AsyncOperationProcessedEvent} on behalf of domain consumers that
 * handle events implementing {@link AsyncOperation}.
 * <p>
 * Consumers call {@link #emitProcessedIfAsync} in a {@code finally} block after
 * processing the domain event. If the message does not belong to an async operation
 * (i.e. {@code operationId} is {@code null}), the call is a no-op.
 */
@Singleton
@Slf4j
public class AsyncOperationService {

    private final BroadcastQueueInterface<AsyncOperationProcessedEvent> asyncOperationProcessedEventQueue;

    @Inject
    public AsyncOperationService(BroadcastQueueInterface<AsyncOperationProcessedEvent> asyncOperationProcessedEventQueue) {
        this.asyncOperationProcessedEventQueue = Objects.requireNonNull(asyncOperationProcessedEventQueue);
    }

    /**
     * Emits an {@link AsyncOperationProcessedEvent} when {@code message} carries a non-null
     * {@link AsyncOperation#operationId() operation id}. Otherwise, no-op.
     *
     * @param message the processed domain message.
     * @param tenantId the tenant of the affected resource.
     * @param itemId the uid of the affected resource (e.g. execution id, trigger uid).
     * @param outcome the processing outcome.
     * @param error the error message when {@code outcome} is {@code FAILED}, otherwise {@code null}.
     */
    public void emitProcessedIfAsync(AsyncOperation message,
        String tenantId,
        String itemId,
        AsyncOperationProcessedEvent.Outcome outcome,
        @Nullable String error) {
        String operationId = message.operationId();
        if (operationId == null) {
            return;
        }
        emit(new AsyncOperationProcessedEvent(operationId, tenantId, itemId, outcome, error, Instant.now()));
    }

    /**
     * Emits {@code event} for a producer that runs the operation itself rather than consuming an
     * {@link AsyncOperation} message. A failure to emit is logged, not thrown.
     */
    public void emit(AsyncOperationProcessedEvent event) {
        try {
            asyncOperationProcessedEventQueue.emit(event);
        } catch (QueueException e) {
            log.error("Failed to emit AsyncOperationProcessedEvent for op {} item {}. Ignored", event.operationId(), event.itemId(), e);
        }
    }

    /**
     * Emits what a worker reported for an operation. When a terminal result cannot be published, such as an answer
     * over the queue message limit, a failure without the answer is published in its place so that the operation
     * still ends.
     *
     * @return whether an event reached the queue.
     */
    public boolean emitOperationResult(WorkerOperationResult result) {
        try {
            asyncOperationProcessedEventQueue.emit(result.toEvent());
            return true;
        } catch (QueueException e) {
            log.error("Unable to emit the result of operation '{}'.", result.operationId(), e);
            return result.isTerminal() && emitUnpublishable(result, e);
        }
    }

    /**
     * Ends the worker operation {@code operationId} as {@link OperationResult.Failed} when its worker cannot report it.
     * A failure to emit is logged, not thrown.
     */
    public void failOperation(String operationId, OperationScope scope, OperationError.Code code, String message) {
        emit(failed(operationId, scope, code, message).toEvent());
    }

    private boolean emitUnpublishable(WorkerOperationResult result, QueueException cause) {
        OperationError.Code code = cause instanceof MessageTooBigException ? OperationError.Code.PAYLOAD_TOO_LARGE : OperationError.Code.OPERATION_FAILED;
        WorkerOperationResult failed = failed(result.operationId(), result.scope(), code, "The answer of the operation could not be published: %s".formatted(cause.getMessage()));
        try {
            asyncOperationProcessedEventQueue.emit(failed.toEvent());
            return true;
        } catch (QueueException e) {
            log.error("Unable to emit the failure of operation '{}'.", result.operationId(), e);
            return false;
        }
    }

    private static WorkerOperationResult failed(String operationId, OperationScope scope, OperationError.Code code, String message) {
        return WorkerOperationResult.ended(operationId, scope, new OperationResult.Failed<>(new OperationError(code, message)));
    }
}
