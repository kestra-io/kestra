package io.kestra.executor.statemachine;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.LoopExecutionEvent;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.State;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.executor.testkit.Executions;
import io.kestra.executor.testkit.ExecutorTestHarness;
import io.kestra.executor.testkit.Flows;
import io.kestra.executor.testkit.Results;

import static io.kestra.executor.testkit.HarnessAssert.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

class LoopPauseCancelTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant AFTER_PAUSE_DURATION = Instant.parse("2100-01-01T00:00:00Z");

    private final ExecutorTestHarness harness = ExecutorTestHarness.create();

    @Test
    void shouldEndExecutionCancelledAndCountIterationOnceWhenPauseCancelsInsideLoop() throws Exception {
        FlowWithSource flow = Flows.yaml("""
            id: loop-pause-cancel
            namespace: io.kestra.tests
            tasks:
              - id: loop
                type: io.kestra.plugin.core.flow.Loop
                values: ["a", "b"]
                concurrencyLimit: 1
                tasks:
                  - id: pause
                    type: io.kestra.plugin.core.flow.Pause
                    pauseDuration: PT2S
                    behavior: CANCEL
              - id: after
                type: io.kestra.plugin.core.log.Log
                message: after
            """);
        harness.registerFlow(flow);
        Execution created = Executions.created(flow);

        harness.run(created, task -> Results.success(task, T0));
        assertThat(harness).hasExecutionInState(created, State.Type.PAUSED);

        harness.tickExecutionDelays(AFTER_PAUSE_DURATION);
        harness.run(List.of(), task -> Results.success(task, T0));

        assertThat(harness).hasExecutionInState(created, State.Type.CANCELLED);
        assertThat(harness.loopEvents()).extracting(LoopExecutionEvent::state)
            .containsExactly(State.Type.PAUSED, State.Type.CANCELLED);

        Execution persisted = harness.executionStateStore().findByIdWithoutAcl(created.getId());
        TaskRun loopTaskRun = persisted.findTaskRunsByTaskId("loop").getFirst();
        assertThat(loopTaskRun.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);

        Map<String, Object> loopOutputs = taskOutputs(created, loopTaskRun);
        assertThat(loopOutputs)
            .containsEntry("terminatedIterations", Map.of("CANCELLED", 1));
    }

    @Test
    void shouldContinueNextIterationWhenPauseCancelsWithTransmitFailedFalse() throws Exception {
        FlowWithSource flow = Flows.yaml("""
            id: loop-pause-cancel-no-transmit
            namespace: io.kestra.tests
            tasks:
              - id: loop
                type: io.kestra.plugin.core.flow.Loop
                values: ["a", "b"]
                concurrencyLimit: 1
                transmitFailed: false
                tasks:
                  - id: pause
                    type: io.kestra.plugin.core.flow.Pause
                    pauseDuration: PT2S
                    behavior: CANCEL
              - id: after
                type: io.kestra.plugin.core.log.Log
                message: after
            """);
        harness.registerFlow(flow);
        Execution created = Executions.created(flow);

        harness.run(created, task -> Results.success(task, T0));
        assertThat(harness).hasExecutionInState(created, State.Type.PAUSED);

        harness.tickExecutionDelays(AFTER_PAUSE_DURATION);
        harness.run(List.of(), task -> Results.success(task, T0));
        assertThat(harness).hasExecutionInState(created, State.Type.PAUSED);

        harness.tickExecutionDelays(AFTER_PAUSE_DURATION);
        harness.run(List.of(), task -> Results.success(task, T0));

        assertThat(harness).hasExecutionInState(created, State.Type.SUCCESS);
        assertThat(harness.loopEvents()).extracting(LoopExecutionEvent::state)
            .containsExactly(State.Type.PAUSED, State.Type.CANCELLED, State.Type.PAUSED, State.Type.CANCELLED);

        Execution persisted = harness.executionStateStore().findByIdWithoutAcl(created.getId());
        TaskRun loopTaskRun = persisted.findTaskRunsByTaskId("loop").getFirst();
        assertThat(loopTaskRun.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        Map<String, Object> loopOutputs = taskOutputs(created, loopTaskRun);
        assertThat(loopOutputs)
            .containsEntry("terminatedIterations", Map.of("CANCELLED", 2));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> taskOutputs(Execution execution, TaskRun taskRun) throws Exception {
        byte[] value = harness.taskOutputRepository()
            .findById(execution.getTenantId(), taskRun.getId())
            .orElseThrow()
            .value();
        return JacksonMapper.ofIon().readValue(value, Map.class);
    }
}
