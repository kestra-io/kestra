package io.kestra.core.runners;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.kestra.core.models.operations.OperationError;
import io.kestra.core.models.operations.OperationResult;
import io.kestra.core.models.operations.OperationScope;
import io.kestra.core.models.operations.UntypedOutput;
import io.kestra.core.worker.models.WorkerOperationResult;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

@Data
@SuperBuilder
@NoArgsConstructor
public class WorkerOperationRunning extends WorkerJobRunning {
    public static final String TYPE = "operation";

    @NotNull
    @JsonInclude
    private final String type = TYPE;

    @NotNull
    private String operationId;

    @NotNull
    private OperationScope scope;

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean isLegacy() {
        return false;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public String uid() {
        return operationId;
    }

    /**
     * The result that ends this operation once its worker is gone: an operation is never resubmitted.
     */
    public WorkerOperationResult workerLost(String message) {
        OperationResult<UntypedOutput> failed = new OperationResult.Failed<>(new OperationError(OperationError.Code.WORKER_LOST, message));
        return WorkerOperationResult.ended(operationId, scope, failed);
    }

    public static WorkerOperationRunning of(WorkerOperation workerOperation, WorkerInstance workerInstance) {
        return WorkerOperationRunning.builder()
            .operationId(workerOperation.getOperationId())
            .scope(workerOperation.getScope())
            .workerInstance(workerInstance)
            .build();
    }
}
