package io.kestra.controller.grpc.services;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.protobuf.ByteString;

import io.kestra.controller.grpc.WorkerReportRequest;
import io.kestra.controller.grpc.WorkerReportResponse;
import io.kestra.core.reporter.ServerEventSender;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.services.InstanceService;

import io.grpc.stub.StreamObserver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GrpcWorkerReportingServiceTest {

    @Test
    @SuppressWarnings("unchecked")
    void shouldRelayEventWithControllerInstanceUuidWhenWorkerSendsNone() throws Exception {
        // Given
        ServerEventSender sender = mock(ServerEventSender.class);
        InstanceService instanceService = mock(InstanceService.class);
        when(instanceService.fetch()).thenReturn("instance-1");
        StreamObserver<WorkerReportResponse> observer = mock(StreamObserver.class);
        String workerEvent = """
            {"instanceUuid":null,"serverType":"WORKER","pluginMetrics":[{"type":"io.kestra.Task","count":2.0}]}""";
        WorkerReportRequest request = WorkerReportRequest.newBuilder()
            .setEventType("PLUGIN_METRICS")
            .setPayload(ByteString.copyFromUtf8(workerEvent))
            .build();

        // When
        new GrpcWorkerReportingService(sender, instanceService).sendReport(request, observer);

        // Then
        ArgumentCaptor<byte[]> relayed = ArgumentCaptor.forClass(byte[].class);
        verify(sender).sendRaw(relayed.capture(), org.mockito.ArgumentMatchers.eq("PLUGIN_METRICS"));
        JsonNode event = JacksonMapper.ofJson().readTree(relayed.getValue());
        assertThat(event.get("instanceUuid").asText()).isEqualTo("instance-1");
        assertThat(event.get("serverType").asText()).isEqualTo("WORKER");
        assertThat(event.get("pluginMetrics").get(0).get("count").asDouble()).isEqualTo(2.0);
    }
}
