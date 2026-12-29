package io.kestra.controller.grpc.services;

import io.kestra.controller.RequiresControllerServer;
import io.kestra.controller.grpc.StoredTaskOutput;
import io.kestra.controller.grpc.TaskOutputServiceGrpc;
import io.kestra.controller.grpc.TaskOutputsRequest;
import io.kestra.controller.grpc.TaskOutputsResponse;
import io.kestra.controller.grpc.WorkerControllerService;
import io.kestra.controller.messages.RequestOrResponseHeaderFactory;
import io.kestra.core.models.executions.TaskOutput;
import io.kestra.core.runners.TaskOutputStateStore;
import io.kestra.core.worker.models.WorkerInfo;

import com.google.protobuf.ByteString;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * gRPC service giving the workers read access to the stored task outputs, whose secrets are still encrypted.
 */
@Slf4j
@Singleton
@RequiresControllerServer
public class GrpcTaskOutputControllerService extends TaskOutputServiceGrpc.TaskOutputServiceImplBase implements WorkerControllerService {
    private final TaskOutputStateStore taskOutputStateStore;
    private final WorkerInfo workerInfo;

    @Inject
    public GrpcTaskOutputControllerService(final TaskOutputStateStore taskOutputStateStore, final WorkerInfo workerInfo) {
        this.taskOutputStateStore = taskOutputStateStore;
        this.workerInfo = workerInfo;
    }

    @Override
    public void findByIds(TaskOutputsRequest request, StreamObserver<TaskOutputsResponse> responseObserver) {
        try {
            TaskOutputsResponse.Builder response = TaskOutputsResponse.newBuilder()
                .setHeader(RequestOrResponseHeaderFactory.create(workerInfo.getWorkerId()));
            taskOutputStateStore.findByIds(request.getTenantId(), request.getTaskRunIdsList())
                .forEach(output -> response.addOutputs(toProto(output)));

            responseObserver.onNext(response.build());
            responseObserver.onCompleted();
        } catch (Exception e) {
            log.error("Error during findByIds", e);
            responseObserver.onError(Status.INTERNAL.withDescription(e.getMessage()).withCause(e).asRuntimeException());
        }
    }

    private static StoredTaskOutput toProto(TaskOutput output) {
        StoredTaskOutput.Builder builder = StoredTaskOutput.newBuilder()
            .setTaskRunId(output.taskRunId())
            .setExecutionId(output.executionId());
        if (output.value() != null) {
            builder.setValue(ByteString.copyFrom(output.value()));
        }
        if (output.uri() != null) {
            builder.setUri(output.uri());
        }
        return builder.build();
    }
}
