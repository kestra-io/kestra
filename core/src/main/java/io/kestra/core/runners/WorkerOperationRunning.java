package io.kestra.core.runners;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.kestra.core.operations.OperationScope;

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

    public static WorkerOperationRunning of(WorkerOperation workerOperation, WorkerInstance workerInstance) {
        return WorkerOperationRunning.builder()
            .operationId(workerOperation.getOperationId())
            .scope(workerOperation.getScope())
            .workerInstance(workerInstance)
            .build();
    }
}
