package io.kestra.worker.reporter;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.fasterxml.jackson.databind.JsonNode;

import io.kestra.controller.grpc.WorkerReportResponse;
import io.kestra.controller.grpc.WorkerReportingServiceGrpc.WorkerReportingServiceBlockingStub;
import io.kestra.controller.grpc.services.GrpcWorkerReportingService;
import io.kestra.core.metrics.MetricRegistry;
import io.kestra.core.reporter.ServerEventSender;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.services.InstanceService;
import io.kestra.plugin.core.log.Log;
import io.kestra.worker.services.WorkerReportableScheduler;

import io.grpc.stub.StreamObserver;
import io.micronaut.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkerReportingTest {

    @Test
    void shouldDeliverTaskMetricsToReceiverWhenWorkerReports() throws Exception {
        try (
            ApplicationContext context = ApplicationContext.builder()
                .deduceEnvironment(false)
                .environments("test", "workerservertype")
                .start()
        ) {
            // Given a controller relaying to a mock receiver, reached by the worker through its gRPC stub
            ServerEventSender receiver = mock(ServerEventSender.class);
            InstanceService instanceService = mock(InstanceService.class);
            when(instanceService.fetch()).thenReturn("instance-1");
            GrpcWorkerReportingService controller = new GrpcWorkerReportingService(receiver, instanceService);

            WorkerReportingServiceBlockingStub stub = mock(WorkerReportingServiceBlockingStub.class);
            when(stub.sendReport(any())).thenAnswer(invocation ->
            {
                AtomicReference<WorkerReportResponse> response = new AtomicReference<>();
                controller.sendReport(invocation.getArgument(0), new StreamObserver<>() {
                    @Override
                    public void onNext(WorkerReportResponse value) {
                        response.set(value);
                    }

                    @Override
                    public void onError(Throwable t) {
                    }

                    @Override
                    public void onCompleted() {
                    }
                });
                return response.get();
            });
            context.registerSingleton(WorkerReportingServiceBlockingStub.class, stub);

            // and a task that ran twice on the worker
            String taskType = Log.class.getName();
            var duration = context.getBean(MetricRegistry.class).timer(
                MetricRegistry.METRIC_WORKER_ENDED_DURATION,
                MetricRegistry.METRIC_WORKER_ENDED_DURATION_DESCRIPTION,
                MetricRegistry.TAG_TASK_TYPE, taskType
            );
            duration.record(Duration.ofMillis(100));
            duration.record(Duration.ofMillis(300));

            // When
            context.getBean(WorkerReportableScheduler.class).tick();

            // Then
            ArgumentCaptor<byte[]> payload = ArgumentCaptor.forClass(byte[].class);
            verify(receiver).sendRaw(payload.capture(), eq("PLUGIN_METRICS"));
            JsonNode event = JacksonMapper.ofJson().readTree(payload.getValue());
            assertThat(event.get("serverType").asText()).isEqualTo("WORKER");
            assertThat(event.get("instanceUuid").asText()).isEqualTo("instance-1");
            assertThat(event.get("pluginMetrics")).anySatisfy(metric ->
            {
                assertThat(metric.get("type").asText()).isEqualTo(taskType);
                assertThat(metric.get("count").asDouble()).isEqualTo(2);
                assertThat(metric.get("totalTime").asDouble()).isEqualTo(400);
                assertThat(metric.get("meanTime").asDouble()).isEqualTo(200);
            });
            verify(receiver).sendRaw(any(), eq("SYSTEM_INFORMATION"));
        }
    }
}
