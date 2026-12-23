package io.kestra.core.runners;

import java.time.Duration;
import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.kestra.core.operations.OperationScope;
import io.kestra.core.operations.UntypedOperation;

import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Data;

/**
 * An operation sent to a worker, beside tasks and triggers. It carries no plugin class, so only the worker needs the
 * operation's plugin.
 */
@Data
@Builder
public class WorkerOperation extends WorkerJob {
    public static final String TYPE = "operation";

    @NotNull
    @JsonInclude
    private final String type = TYPE;

    @NotNull
    private String operationId;

    @NotNull
    private OperationScope scope;

    @NotNull
    private UntypedOperation operation;

    @NotNull
    private Duration timeout;

    /** The worker must have answered by this instant: it skips the operation past it, and stops it then. */
    @NotNull
    private Instant expiresAt;

    /**
     * {@inheritDoc}
     */
    @Override
    public String uid() {
        return operationId;
    }
}
