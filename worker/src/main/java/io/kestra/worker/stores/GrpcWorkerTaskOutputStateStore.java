package io.kestra.worker.stores;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import io.kestra.controller.config.WorkerControllersConfiguration;
import io.kestra.controller.grpc.TaskOutputServiceGrpc;
import io.kestra.controller.grpc.TaskOutputsRequest;
import io.kestra.controller.messages.RequestOrResponseHeaderFactory;
import io.kestra.core.models.executions.TaskOutput;
import io.kestra.core.runners.DefaultTaskOutputStateStore;
import io.kestra.core.runners.TaskOutputStateStore;
import io.kestra.core.worker.models.WorkerInfo;

import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Worker-side implementation of {@link TaskOutputStateStore} that reads the outputs from the controller via gRPC.
 */
@Singleton
@Requires(property = "kestra.server-type", value = "WORKER")
@Replaces(DefaultTaskOutputStateStore.class)
public class GrpcWorkerTaskOutputStateStore implements TaskOutputStateStore {
    private final TaskOutputServiceGrpc.TaskOutputServiceBlockingStub taskOutputStub;
    private final WorkerInfo workerInfo;
    private final Duration deadline;

    @Inject
    public GrpcWorkerTaskOutputStateStore(final TaskOutputServiceGrpc.TaskOutputServiceBlockingStub taskOutputStub, final WorkerInfo workerInfo,
        final WorkerControllersConfiguration workerControllersConfiguration) {
        this.taskOutputStub = taskOutputStub;
        this.workerInfo = workerInfo;
        this.deadline = workerControllersConfiguration.waitForReady().deadline();
    }

    @Override
    public List<TaskOutput> findByIds(String tenantId, List<String> taskRunIds) {
        if (taskRunIds.isEmpty()) {
            return List.of();
        }

        TaskOutputsRequest request = TaskOutputsRequest.newBuilder()
            .setHeader(RequestOrResponseHeaderFactory.create(workerInfo.getWorkerId()))
            .setTenantId(tenantId)
            .addAllTaskRunIds(taskRunIds)
            .build();

        return taskOutputStub.withDeadlineAfter(deadline.toMillis(), TimeUnit.MILLISECONDS).findByIds(request).getOutputsList().stream()
            .map(
                output -> new TaskOutput(
                    output.getTaskRunId(),
                    tenantId,
                    output.getExecutionId(),
                    output.hasValue() ? output.getValue().toByteArray() : null,
                    output.hasUri() ? output.getUri() : null
                )
            )
            .toList();
    }
}
