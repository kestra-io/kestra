package io.kestra.executor.statemachine;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.kestra.core.events.EventId;
import io.kestra.core.executor.command.Create;
import io.kestra.core.metrics.MetricRegistry;
import io.kestra.core.models.executions.ExecutionId;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.utils.IdUtils;
import io.kestra.executor.testkit.ExecutorTestHarness;
import io.kestra.executor.testkit.Flows;

import io.micrometer.core.instrument.Timer;

import static org.assertj.core.api.Assertions.assertThat;

class ExecutionCommandMetricsTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    private final ExecutorTestHarness harness = ExecutorTestHarness.create();

    @Test
    void shouldRecordLatencyBetweenSendAndProcessingWhenCommandIsConsumed() {
        // Given
        FlowWithSource flow = registerFlow();
        harness.clock().set(T0);
        Create command = create(flow, T0.minus(Duration.ofSeconds(30)));

        // When
        harness.step(command);

        // Then
        Timer latency = harness.metricRegistry()
            .find(MetricRegistry.METRIC_EXECUTOR_EXECUTION_COMMAND_LATENCY)
            .tag(MetricRegistry.TAG_EXECUTION_COMMAND_TYPE, "CREATE")
            .timer();
        assertThat(latency).isNotNull();
        assertThat(latency.count()).isEqualTo(1);
        assertThat(latency.totalTime(TimeUnit.SECONDS)).isEqualTo(30);
        assertThat(harness.metricRegistry().findTimer(MetricRegistry.METRIC_EXECUTOR_EXECUTION_COMMAND_PROCESS_DURATION).count()).isEqualTo(1);
    }

    @Test
    void shouldStillHandleCommandWithoutRecordingLatencyWhenTimestampIsMissing() {
        // Given
        FlowWithSource flow = registerFlow();
        Create command = create(flow, null);

        // When
        harness.step(command);

        // Then
        assertThat(harness.executionStateStore().findByIdWithoutAcl(command.executionId())).isNotNull();
        assertThat(harness.metricRegistry().findTimer(MetricRegistry.METRIC_EXECUTOR_EXECUTION_COMMAND_LATENCY)).isNull();
        assertThat(harness.metricRegistry().findTimer(MetricRegistry.METRIC_EXECUTOR_EXECUTION_COMMAND_PROCESS_DURATION).count()).isEqualTo(1);
    }

    private FlowWithSource registerFlow() {
        FlowWithSource flow = Flows.yaml("""
            id: flow
            namespace: io.kestra.tests
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            """);
        harness.registerFlow(flow);
        return flow;
    }

    private static Create create(FlowWithSource flow, Instant sentAt) {
        return new Create(
            new ExecutionId(flow.getTenantId(), flow.getNamespace(), flow.getId(), IdUtils.create(), null),
            sentAt,
            EventId.create(),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null
        );
    }
}
