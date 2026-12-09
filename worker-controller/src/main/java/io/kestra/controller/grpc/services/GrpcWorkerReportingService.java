package io.kestra.controller.grpc.services;

import java.io.IOException;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import io.kestra.controller.grpc.WorkerControllerService;
import io.kestra.controller.grpc.WorkerReportRequest;
import io.kestra.controller.grpc.WorkerReportResponse;
import io.kestra.controller.grpc.WorkerReportingServiceGrpc;
import io.kestra.core.reporter.ServerEventSender;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.services.InstanceService;

import io.grpc.stub.StreamObserver;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * gRPC service that receives server events reports from workers and relays them
 * to the reporting endpoint via the {@link ServerEventSender}.
 * <p>
 * The worker sends a pre-built {@code ServerEvent} as JSON bytes, without its instance uuid since a
 * worker has no database. This service sets it, then forwards those bytes using {@link ServerEventSender#sendRaw(byte[], String)},
 * which adds the appropriate headers (including EE license headers when applicable).
 */
@Singleton
@Slf4j
public class GrpcWorkerReportingService
    extends WorkerReportingServiceGrpc.WorkerReportingServiceImplBase
    implements WorkerControllerService {

    private static final ObjectMapper OBJECT_MAPPER = JacksonMapper.ofJson();

    private final ServerEventSender serverEventSender;
    private final InstanceService instanceService;

    @Inject
    public GrpcWorkerReportingService(ServerEventSender serverEventSender, InstanceService instanceService) {
        this.serverEventSender = serverEventSender;
        this.instanceService = instanceService;
    }

    /** {@inheritDoc} */
    @Override
    public void sendReport(WorkerReportRequest request, StreamObserver<WorkerReportResponse> responseObserver) {
        try {
            String eventType = request.getEventType();
            byte[] payload = withInstanceUuid(request.getPayload().toByteArray());

            serverEventSender.sendRaw(payload, eventType);

            responseObserver.onNext(
                WorkerReportResponse.newBuilder()
                    .setHeader(request.getHeader())
                    .setSuccess(true)
                    .build()
            );
            responseObserver.onCompleted();
        } catch (Exception e) {
            log.warn("Failed to relay worker server events report", e);
            responseObserver.onNext(
                WorkerReportResponse.newBuilder()
                    .setSuccess(false)
                    .build()
            );
            responseObserver.onCompleted();
        }
    }

    private byte[] withInstanceUuid(byte[] payload) throws IOException {
        ObjectNode event = (ObjectNode) OBJECT_MAPPER.readTree(payload);
        event.put("instanceUuid", instanceService.fetch());
        return OBJECT_MAPPER.writeValueAsBytes(event);
    }
}
