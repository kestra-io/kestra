package io.kestra.executor.statemachine;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.State;
import io.kestra.core.runners.FollowExecutionEvent;
import io.kestra.core.runners.WorkerTask;
import io.kestra.executor.testkit.Executions;
import io.kestra.executor.testkit.ExecutorTestHarness;
import io.kestra.executor.testkit.Flows;
import io.kestra.executor.testkit.Results;
import io.kestra.executor.testkit.ScriptedWorker;

import static io.kestra.executor.testkit.HarnessAssert.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

class RetryNewExecutionErrorsTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant AFTER_ANY_RETRY_DELAY = Instant.parse("2100-01-01T00:00:00Z");

    private static final String NEW_EXECUTION_RETRY = """
        retry:
          behavior: CREATE_NEW_EXECUTION
          type: constant
          interval: PT1S
          maxAttempts: 2
        """;
    private static final String FLOW_ERRORS = """
        errors:
          - id: handler
            type: io.kestra.plugin.core.log.Log
            message: handler
        """;

    private final ExecutorTestHarness harness = ExecutorTestHarness.create();
    private final List<WorkerTask> dispatched = new ArrayList<>();

    @Test
    void shouldRunTheErrorsBranchInTheLastExecutionWhenATopLevelTaskExhaustsItsRetries() {
        FlowWithSource flow = Flows.yaml("""
            id: new-execution-retry-top-level
            namespace: io.kestra.tests
            tasks:
              - id: flaky
                type: io.kestra.plugin.core.log.Log
                message: flaky
            """ + NEW_EXECUTION_RETRY.indent(4) + FLOW_ERRORS);

        Execution created = runUntilQuiet(flow, failing("flaky"));

        assertThat(dispatchedTaskIds()).containsExactly("flaky", "flaky", "handler");
        assertThat(harness).hasExecutionInState(created, State.Type.RETRIED).hasExecutionInState(replacementOf(created), State.Type.FAILED);
    }

    @Test
    void shouldRunTheErrorsBranchInTheLastExecutionWhenASequentialChildExhaustsItsRetries() {
        FlowWithSource flow = Flows.yaml("""
            id: new-execution-retry-sequential
            namespace: io.kestra.tests
            tasks:
              - id: sequential
                type: io.kestra.plugin.core.flow.Sequential
                tasks:
                  - id: flaky
                    type: io.kestra.plugin.core.log.Log
                    message: flaky
            """ + NEW_EXECUTION_RETRY.indent(8) + FLOW_ERRORS);

        Execution created = runUntilQuiet(flow, failing("flaky"));

        assertThat(dispatchedTaskIds()).containsExactly("flaky", "flaky", "handler");
        assertThat(harness).hasExecutionInState(created, State.Type.RETRIED).hasExecutionInState(replacementOf(created), State.Type.FAILED);
    }

    @Test
    void shouldRunTheErrorsBranchInTheLastExecutionWhenAWorkingDirectoryChildExhaustsItsRetries() {
        FlowWithSource flow = Flows.yaml("""
            id: new-execution-retry-working-directory
            namespace: io.kestra.tests
            tasks:
              - id: working-directory
                type: io.kestra.plugin.core.flow.WorkingDirectory
                tasks:
                  - id: flaky
                    type: io.kestra.plugin.core.log.Log
                    message: flaky
            """ + NEW_EXECUTION_RETRY.indent(8) + FLOW_ERRORS);

        Execution created = runUntilQuiet(flow, failing("flaky"));

        Execution replacement = replacementOf(created);
        assertThat(dispatchedTaskIds(replacement)).containsExactly("working-directory_open", "flaky", "working-directory_close", "handler");
        assertThat(harness).hasExecutionInState(created, State.Type.RETRIED).hasExecutionInState(replacement, State.Type.FAILED);
    }

    private Execution runUntilQuiet(FlowWithSource flow, ScriptedWorker worker) {
        harness.registerFlow(flow);
        Execution created = Executions.created(flow);
        harness.run(created, worker);
        // fire every retry; more ticks than maxAttempts so an extra retry would show in the dispatched tasks
        for (int i = 0; i < 4; i++) {
            harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY);
            harness.run(List.of(), worker);
        }
        return created;
    }

    /** maxAttempts 2 allows exactly one replacement execution. */
    private Execution replacementOf(Execution original) {
        List<String> replacementIds = harness.followExecutionEventQueue().emitted().stream()
            .map(FollowExecutionEvent::executionId)
            .filter(executionId -> !executionId.equals(original.getId()))
            .distinct()
            .toList();
        assertThat(replacementIds).as("the executions created by the retries").hasSize(1);
        return harness.executionStateStore().findByIdWithoutAcl(replacementIds.getFirst());
    }

    private ScriptedWorker failing(String taskId) {
        return task ->
        {
            dispatched.add(task);
            return Results.onWorker(taskId.equals(task.getTaskRun().getTaskId()) ? Results.failed(task, T0) : Results.success(task, T0));
        };
    }

    private List<String> dispatchedTaskIds() {
        return dispatched.stream().map(task -> task.getTaskRun().getTaskId()).toList();
    }

    private List<String> dispatchedTaskIds(Execution execution) {
        return dispatched.stream()
            .filter(task -> task.getTaskRun().getExecutionId().equals(execution.getId()))
            .map(task -> task.getTaskRun().getTaskId())
            .toList();
    }
}
