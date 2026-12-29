package io.kestra.worker;

import java.time.Duration;

import io.kestra.controller.GrpcChannelManager;
import io.kestra.controller.config.WorkerControllersConfiguration;
import io.kestra.controller.grpc.*;
import io.kestra.controller.grpc.CheckpointServiceGrpc.CheckpointServiceBlockingStub;
import io.kestra.controller.grpc.ConnectControllerServiceGrpc.ConnectControllerServiceBlockingStub;
import io.kestra.controller.grpc.KVMetadataServiceGrpc.KVMetadataServiceBlockingStub;
import io.kestra.controller.grpc.LivenessControllerServiceGrpc.LivenessControllerServiceBlockingStub;
import io.kestra.controller.grpc.NamespaceFileMetadataServiceGrpc.NamespaceFileMetadataServiceBlockingStub;
import io.kestra.controller.grpc.WorkerControllerServiceGrpc.WorkerControllerServiceBlockingStub;
import io.kestra.controller.grpc.WorkerControllerServiceGrpc.WorkerControllerServiceStub;
import io.kestra.controller.grpc.WorkerFlowMetaStoreServiceGrpc.WorkerFlowMetaStoreServiceBlockingStub;
import io.kestra.controller.grpc.WorkerReportingServiceGrpc;

import io.grpc.Deadline;
import io.grpc.stub.AbstractStub;
import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Factory for creating gRPC stubs for worker services.
 */
@Factory
public class GrpcStubFactory {

    @Inject
    WorkerControllersConfiguration workerControllersConfiguration;

    @Bean
    @Singleton
    public WorkerControllerServiceBlockingStub blockingWorkerServiceStub(GrpcChannelManager manager) {
        return WorkerControllerServiceGrpc.newBlockingStub(manager.getDefaultChannel());
    }

    @Bean
    @Singleton
    public WorkerControllerServiceStub asyncWorkerServiceStub(GrpcChannelManager manager) {
        return withWaitForReady(WorkerControllerServiceGrpc.newStub(manager.getDefaultChannel()), false);
    }

    @Bean
    @Singleton
    public LivenessControllerServiceBlockingStub workerServiceStub(GrpcChannelManager manager) {
        return LivenessControllerServiceGrpc.newBlockingStub(manager.getDefaultChannel());
    }

    @Bean
    @Singleton
    public ConnectControllerServiceBlockingStub connectControllerServiceBlockingStub(GrpcChannelManager manager) {
        ConnectControllerServiceBlockingStub stub = ConnectControllerServiceGrpc.newBlockingStub(manager.getDefaultChannel());
        // Only set wait-for-ready here; deadline is applied per-call to avoid a stale absolute timestamp on a singleton.
        return withWaitForReady(stub, false);
    }

    @Bean
    @Singleton
    public WorkerFlowMetaStoreServiceBlockingStub workerFlowMetaStoreServiceBlockingStub(GrpcChannelManager manager) {
        return WorkerFlowMetaStoreServiceGrpc.newBlockingStub(manager.getDefaultChannel());
    }

    @Bean
    @Singleton
    public KVMetadataServiceBlockingStub kvMetadataServiceBlockingStub(GrpcChannelManager manager) {
        return KVMetadataServiceGrpc.newBlockingStub(manager.getDefaultChannel());
    }

    @Bean
    @Singleton
    public CheckpointServiceBlockingStub checkpointServiceBlockingStub(GrpcChannelManager manager) {
        return CheckpointServiceGrpc.newBlockingStub(manager.getDefaultChannel());
    }

    @Bean
    @Singleton
    public TaskOutputServiceGrpc.TaskOutputServiceBlockingStub taskOutputServiceBlockingStub(GrpcChannelManager manager) {
        return withWaitForReady(TaskOutputServiceGrpc.newBlockingStub(manager.getDefaultChannel()), false);
    }

    @Bean
    @Singleton
    public KVStoreServiceGrpc.KVStoreServiceStub kvStoreServiceStub(GrpcChannelManager manager) {
        return KVStoreServiceGrpc.newStub(manager.getDefaultChannel());
    }

    @Bean
    @Singleton
    public KVStoreServiceGrpc.KVStoreServiceBlockingStub kvStoreServiceBlockingStub(GrpcChannelManager manager) {
        return KVStoreServiceGrpc.newBlockingStub(manager.getDefaultChannel());
    }

    @Bean
    @Singleton
    public NamespaceFileMetadataServiceBlockingStub namespaceFileMetadataServiceBlockingStub(GrpcChannelManager manager) {
        return NamespaceFileMetadataServiceGrpc.newBlockingStub(manager.getDefaultChannel());
    }

    @Bean
    @Singleton
    public NamespaceFileContentServiceGrpc.NamespaceFileContentServiceStub namespaceFileContentServiceStub(GrpcChannelManager manager) {
        return NamespaceFileContentServiceGrpc.newStub(manager.getDefaultChannel());
    }

    @Bean
    @Singleton
    public NamespaceFileContentServiceGrpc.NamespaceFileContentServiceBlockingStub namespaceFileContentServiceBlockingStub(GrpcChannelManager manager) {
        return NamespaceFileContentServiceGrpc.newBlockingStub(manager.getDefaultChannel());
    }

    @Bean
    @Singleton
    public ExecutionLogsServiceGrpc.ExecutionLogsServiceBlockingStub executionLogMetaStore(GrpcChannelManager manager) {
        return ExecutionLogsServiceGrpc.newBlockingStub(manager.getDefaultChannel());
    }

    @Bean
    @Singleton
    public WorkerReportingServiceGrpc.WorkerReportingServiceBlockingStub workerReportingServiceBlockingStub(GrpcChannelManager manager) {
        return WorkerReportingServiceGrpc.newBlockingStub(manager.getDefaultChannel());
    }

    @Bean
    @Singleton
    public <S extends AbstractStub<S>> S withWaitForReady(S stub, boolean deadline) {
        if (workerControllersConfiguration.waitForReady().enabled()) {
            stub = stub.withWaitForReady();
            if (deadline) {
                Duration duration = workerControllersConfiguration.waitForReady().deadline();
                stub = stub.withDeadline(Deadline.after(duration.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS));
            }
        }
        return stub;
    }
}
