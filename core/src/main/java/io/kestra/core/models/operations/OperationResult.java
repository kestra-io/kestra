package io.kestra.core.models.operations;

import java.time.Duration;
import java.time.Instant;
import java.util.function.Function;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * How an operation ended. {@link Succeeded} means it ran and has an answer, even a negative one; every other case
 * means there is no answer.
 *
 * @param <O> the answer of the operation.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "status")
@JsonSubTypes(
    {
        @JsonSubTypes.Type(value = OperationResult.Succeeded.class, name = "SUCCEEDED"),
        @JsonSubTypes.Type(value = OperationResult.Failed.class, name = "FAILED"),
        @JsonSubTypes.Type(value = OperationResult.TimedOut.class, name = "TIMED_OUT"),
        @JsonSubTypes.Type(value = OperationResult.Expired.class, name = "EXPIRED")
    }
)
public sealed interface OperationResult<O extends OperationOutput> {

    record Succeeded<O extends OperationOutput>(O output) implements OperationResult<O> {
    }

    record Failed<O extends OperationOutput>(OperationError error) implements OperationResult<O> {
    }

    record TimedOut<O extends OperationOutput>(Duration timeout) implements OperationResult<O> {
    }

    /**
     * Set when no answer came before {@code expiresAt}, by the waiting side or by a worker that got the operation too late.
     */
    record Expired<O extends OperationOutput>(Instant expiresAt) implements OperationResult<O> {
    }

    /**
     * Converts the answer of a {@link Succeeded} result; the other results carry no answer and are kept as they are.
     */
    default <T extends OperationOutput> OperationResult<T> map(Function<O, T> mapper) {
        return switch (this) {
            case Succeeded<O> succeeded -> new Succeeded<>(mapper.apply(succeeded.output()));
            case Failed<O> failed -> new Failed<>(failed.error());
            case TimedOut<O> timedOut -> new TimedOut<>(timedOut.timeout());
            case Expired<O> expired -> new Expired<>(expired.expiresAt());
        };
    }
}
