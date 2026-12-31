package io.kestra.executor.statemachine;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.State;
import io.kestra.executor.testkit.Executions;
import io.kestra.executor.testkit.ExecutorTestHarness;
import io.kestra.executor.testkit.Flows;
import io.kestra.executor.testkit.ScriptedWorker;

import static io.kestra.executor.testkit.HarnessAssert.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

class TransactionalMessageHandlingTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    private final ExecutorTestHarness harness = ExecutorTestHarness.create();

    @Test
    void shouldEmitTheTerminationInTheTransactionOfTheMessageThatEndedTheExecution() {
        // Given
        FlowWithSource flow = Flows.of(Flows.log("a"));
        harness.registerFlow(flow);
        Execution created = Executions.created(flow);
        List<Boolean> inTransactionWhenTerminated = new ArrayList<>();
        harness.notifyExecutionTerminatedFirstTo(execution -> inTransactionWhenTerminated.add(harness.executionStateStore().isInTransaction()));

        // When
        harness.run(created, ScriptedWorker.succeeding(T0));

        // Then
        assertThat(harness).hasExecutionInState(created, State.Type.SUCCESS);
        assertThat(inTransactionWhenTerminated).containsExactly(true);
        assertThat(harness.executionStateStore().isInTransaction()).isFalse();
    }
}
