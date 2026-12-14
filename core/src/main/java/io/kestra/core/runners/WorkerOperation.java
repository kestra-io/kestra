package io.kestra.core.runners;

import java.time.Duration;
import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.kestra.core.models.operations.OperationScope;
import io.kestra.core.models.operations.UntypedOperation;

import jakarta.annotation.Nullable;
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

    /** After this instant nobody waits for the answer, so a worker skips the operation. */
    @Nullable
    private Instant expiresAt;

    /**
     * {@inheritDoc}
     */
    @Override
    public String uid() {
        return operationId;
    }
}
