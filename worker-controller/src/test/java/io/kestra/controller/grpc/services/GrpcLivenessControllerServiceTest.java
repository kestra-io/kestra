package io.kestra.controller.grpc.services;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.kestra.controller.grpc.HeartbeatRequest;
import io.kestra.controller.grpc.HeartbeatResponse;
import io.kestra.controller.grpc.RequestOrResponseHeader;
import io.kestra.controller.messages.HeartbeatMessage;
import io.kestra.controller.messages.MessageFormats;
import io.kestra.core.server.ServerConfig;
import io.kestra.core.server.ServerInstance;
import io.kestra.core.server.Service;
import io.kestra.core.server.ServiceInstance;
import io.kestra.core.server.ServiceLivenessUpdater;
import io.kestra.core.server.ServiceType;
import io.kestra.core.services.MaintenanceService;
import io.kestra.core.utils.IdUtils;

import io.grpc.Status;
import io.grpc.stub.StreamObserver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class GrpcLivenessControllerServiceTest {

    private final ServiceLivenessUpdater updater = mock(ServiceLivenessUpdater.class);
    private final MaintenanceService maintenanceService = mock(MaintenanceService.class);

    @Test
    void shouldRejectHeartbeatAndSkipUpdateWhenGuardDeniesInstance() {
        // Given
        WorkerTenantAccessGuard guard = new WorkerTenantAccessGuard.Default() {
            @Override
            public void checkHeartbeatIdentity(ServiceInstance instance) {
                throw Status.PERMISSION_DENIED.withDescription("Not your instance.").asRuntimeException();
            }
        };
        GrpcLivenessControllerService service = new GrpcLivenessControllerService(updater, guard, maintenanceService);
        RecordingObserver observer = new RecordingObserver();

        // When
        service.heartbeat(request(new HeartbeatMessage(instance(), Service.ServiceState.DISCONNECTED, "forged")), observer);

        // Then
        assertThat(Status.fromThrowable(observer.error).getCode()).isEqualTo(Status.Code.PERMISSION_DENIED);
        assertThat(observer.responses).isEmpty();
        verifyNoInteractions(updater);
    }

    @Test
    void shouldCheckPayloadInstanceAndUpdateItWhenGuardAllowsHeartbeat() {
        // Given
        List<String> checkedUids = new ArrayList<>();
        WorkerTenantAccessGuard guard = new WorkerTenantAccessGuard.Default() {
            @Override
            public void checkHeartbeatIdentity(ServiceInstance instance) {
                checkedUids.add(instance.uid());
            }
        };
        GrpcLivenessControllerService service = new GrpcLivenessControllerService(updater, guard, maintenanceService);
        RecordingObserver observer = new RecordingObserver();
        ServiceInstance instance = instance();

        // When
        service.heartbeat(request(new HeartbeatMessage(instance, null, null)), observer);

        // Then
        assertThat(checkedUids).containsExactly(instance.uid());
        assertThat(observer.error).isNull();
        assertThat(observer.responses).hasSize(1);
        verify(updater).update(any(ServiceInstance.class));
        verify(updater, never()).update(any(), any(), any());
    }

    private static HeartbeatRequest request(HeartbeatMessage message) {
        return HeartbeatRequest.newBuilder()
            .setHeader(RequestOrResponseHeader.newBuilder().setMessageFormat("JSON").build())
            .setMessage(MessageFormats.JSON.toByteString(message))
            .build();
    }

    private static ServiceInstance instance() {
        return new ServiceInstance(
            IdUtils.create(),
            ServiceType.WORKER,
            Service.ServiceState.RUNNING,
            new ServerInstance(ServerInstance.Type.STANDALONE, "2.0.0", "localhost", null, null),
            Instant.now(),
            Instant.now(),
            null,
            new ServerConfig(Duration.ofSeconds(5), null, null, null, null, null),
            null,
            null,
            0L
        );
    }

    private static class RecordingObserver implements StreamObserver<HeartbeatResponse> {
        private final List<HeartbeatResponse> responses = new ArrayList<>();
        private Throwable error;

        @Override
        public void onNext(HeartbeatResponse value) {
            responses.add(value);
        }

        @Override
        public void onError(Throwable t) {
            error = t;
        }

        @Override
        public void onCompleted() {
        }
    }
}
