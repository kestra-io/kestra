package io.kestra.core.worker.models;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonIgnore;

import io.kestra.core.async.AsyncOperationProcessedEvent.Outcome;
import io.kestra.core.async.AsyncOperationProcessedEvent.Progress;
import io.kestra.core.async.AsyncOperationProcessedEvent;
import io.kestra.core.operations.OperationResult;
import io.kestra.core.operations.OperationScope;
import io.kestra.core.operations.UntypedOutput;

import jakarta.annotation.Nullable;

/**
 * What a worker reports for an operation: progress while it runs, or how it ended.
 *
 * @param partial the latest intermediate value, a snapshot of the answer so far.
 * @param result how the operation ended, or {@code null} while it runs.
 */
public record WorkerOperationResult(
    String operationId,
    OperationScope scope,
    @Nullable Progress progress,
    @Nullable UntypedOutput partial,
    @Nullable OperationResult<UntypedOutput> result) {

    public static WorkerOperationResult running(String operationId, OperationScope scope, @Nullable Progress progress, @Nullable UntypedOutput partial) {
        return new WorkerOperationResult(operationId, scope, progress, partial, null);
    }

    public static WorkerOperationResult ended(String operationId, OperationScope scope, OperationResult<UntypedOutput> result) {
        return new WorkerOperationResult(operationId, scope, null, null, result);
    }

    @JsonIgnore
    public boolean isTerminal() {
        return result != null;
    }

    /**
     * The broadcast event of this result. An operation is its own item, so the item id is the operation id.
     */
    public AsyncOperationProcessedEvent toEvent() {
        Outcome outcome;
        String error = null;
        if (result == null) {
            outcome = Outcome.RUNNING;
        } else if (result instanceof OperationResult.Succeeded<UntypedOutput>) {
            outcome = Outcome.SUCCEEDED;
        } else {
            outcome = Outcome.FAILED;
            error = errorOf(result);
        }
        return new AsyncOperationProcessedEvent(operationId, scope.tenantId(), operationId, outcome, error, progress, partial, result, Instant.now());
    }

    /**
     * @return why {@code result} has no answer, or {@code null} when it succeeded.
     */
    @Nullable
    public static String errorOf(OperationResult<UntypedOutput> result) {
        return switch (result) {
            case OperationResult.Failed<UntypedOutput> failed -> failed.error().message();
            case OperationResult.TimedOut<UntypedOutput> timedOut -> "The operation did not end within its timeout of %s.".formatted(timedOut.timeout());
            case OperationResult.Expired<UntypedOutput> expired -> "No worker answered before %s.".formatted(expired.expiresAt());
            case OperationResult.Succeeded<UntypedOutput> ignored -> null;
        };
    }
}
