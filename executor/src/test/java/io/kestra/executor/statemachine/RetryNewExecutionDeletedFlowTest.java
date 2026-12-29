package io.kestra.executor.statemachine;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionTrigger;
import io.kestra.core.models.executions.LoopExecutionEvent;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.State;
import io.kestra.core.runners.FollowExecutionEvent;
import io.kestra.core.runners.SubflowExecutionEnd;
import io.kestra.core.runners.WorkerTask;
import io.kestra.executor.testkit.Executions;
import io.kestra.executor.testkit.ExecutorTestHarness;
import io.kestra.executor.testkit.Flows;
import io.kestra.executor.testkit.Results;
import io.kestra.executor.testkit.ScriptedWorker;
import io.kestra.executor.testkit.Trace;

import static io.kestra.executor.testkit.HarnessAssert.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

class RetryNewExecutionDeletedFlowTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant AFTER_ANY_RETRY_DELAY = Instant.parse("2100-01-01T00:00:00Z");

    private final ExecutorTestHarness harness = ExecutorTestHarness.create();
    private final FlowWithSource flow = Flows.yaml("""
        id: retry-deleted-flow
        namespace: io.kestra.tests
        retry:
          behavior: CREATE_NEW_EXECUTION
          type: constant
          interval: PT1S
        tasks:
          - id: parallel
            type: io.kestra.plugin.core.flow.Parallel
            tasks:
              - id: other
                type: io.kestra.plugin.core.log.Log
                message: other
              - id: flaky
                type: io.kestra.plugin.core.log.Log
                message: flaky
        """);

    @Test
    void shouldFailTheSubflowAndReportToItsParentWhenTheFlowWasDeletedBeforeTheRetry() {
        Execution child = runUntilRetried(task -> "flaky".equals(task.getTaskRun().getTaskId()) ? Results.failed(task, T0) : Results.success(task, T0));
        harness.deleteFlow(flow);

        List<Trace.Emission> emitted = harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY);

        assertFailedWithoutReplacement(child, emitted);
    }

    @Test
    void shouldFailTheSubflowAndReportToItsParentWhenTheFlowWasDisabledBeforeTheRetry() {
        Execution child = runUntilRetried(task -> "flaky".equals(task.getTaskRun().getTaskId()) ? Results.failed(task, T0) : Results.success(task, T0));
        harness.disableFlow(flow);

        List<Trace.Emission> emitted = harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY);

        assertFailedWithoutReplacement(child, emitted);
    }

    @Test
    void shouldFailTheSubflowAndReportToItsParentWhenAnotherTaskIsStillRunning() {
        Execution child = runUntilRetried(task -> "flaky".equals(task.getTaskRun().getTaskId()) ? Results.failed(task, T0) : null);
        harness.deleteFlow(flow);

        List<Trace.Emission> emitted = harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY);

        assertFailedWithoutReplacement(child, emitted);
    }

    @Test
    void shouldKeepTheStatusSetWhileTheRetryWaitedWhenTheFlowWasDeleted() {
        Execution child = runUntilRetried(task -> "flaky".equals(task.getTaskRun().getTaskId()) ? Results.failed(task, T0) : Results.success(task, T0));
        harness.deleteFlow(flow);
        harness.executionStateStore().save(harness.executionStateStore().findByIdWithoutAcl(child.getId()).withState(State.Type.WARNING));

        List<Trace.Emission> emitted = harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY);

        assertThat(emitted).isEmpty();
        assertThat(harness).hasExecutionInState(child, State.Type.WARNING);
    }

    @Test
    void shouldReportALoopIterationOnceWhenItsOtherTasksEndAfterTheFlowWasDeleted() {
        FlowWithSource loop = Flows.yaml("""
            id: loop-retry-deleted-flow
            namespace: io.kestra.tests
            tasks:
              - id: loop
                type: io.kestra.plugin.core.flow.Loop
                concurrencyLimit: 1
                transmitFailed: false
                values: ["value 1", "value 2"]
                tasks:
                  - id: parallel
                    type: io.kestra.plugin.core.flow.Parallel
                    tasks:
                      - id: slow1
                        type: io.kestra.plugin.core.log.Log
                        message: slow1
                      - id: slow2
                        type: io.kestra.plugin.core.log.Log
                        message: slow2
                      - id: flaky
                        type: io.kestra.plugin.core.log.Log
                        message: flaky
                        retry:
                          behavior: CREATE_NEW_EXECUTION
                          type: constant
                          interval: PT1S
            """);
        harness.registerFlow(loop);
        List<WorkerTask> slow = new ArrayList<>();
        ScriptedWorker worker = task ->
        {
            if ("flaky".equals(task.getTaskRun().getTaskId())) {
                return Results.failed(task, T0);
            }
            slow.add(task);
            return null;
        };
        harness.run(Executions.created(loop), worker);
        List<WorkerTask> slowInFirstIteration = List.copyOf(slow);
        assertThat(slowInFirstIteration).hasSize(2);
        harness.deleteFlow(loop);

        harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY);
        harness.run(slowInFirstIteration.stream().map(task -> Results.success(task, T0)).toList(), worker);

        assertThat(harness.loopEvents()).extracting(LoopExecutionEvent::state).containsExactly(State.Type.FAILED);
    }

    @Test
    void shouldLetAfterExecutionTasksFinishWhenTheFlowWasDeleted() {
        FlowWithSource notified = Flows.yaml("""
            id: after-execution-retry-deleted-flow
            namespace: io.kestra.tests
            retry:
              behavior: CREATE_NEW_EXECUTION
              type: constant
              interval: PT1S
            tasks:
              - id: flaky
                type: io.kestra.plugin.core.log.Log
                message: flaky
            afterExecution:
              - id: after1
                type: io.kestra.plugin.core.log.Log
                message: after1
              - id: after2
                type: io.kestra.plugin.core.log.Log
                message: after2
            """);
        harness.registerFlow(notified);
        List<WorkerTask> after = new ArrayList<>();
        Execution execution = Executions.created(notified);
        harness.run(execution, task ->
        {
            if ("flaky".equals(task.getTaskRun().getTaskId())) {
                return Results.failed(task, T0);
            }
            after.add(task);
            return null;
        });
        harness.deleteFlow(notified);

        harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY);
        harness.run(List.of(Results.success(after.getFirst(), T0)), ScriptedWorker.succeeding(T0));

        Execution ended = harness.executionStateStore().findByIdWithoutAcl(execution.getId());
        assertThat(ended.getState().getHistories()).extracting(State.History::getState)
            .as("it does not wait for a retry again")
            .containsExactly(State.Type.CREATED, State.Type.RUNNING, State.Type.FAILED, State.Type.RETRIED, State.Type.FAILED);
        assertThat(ended.getTaskRunList()).filteredOn(taskRun -> taskRun.getTaskId().startsWith("after"))
            .hasSize(2).allMatch(taskRun -> State.Type.SUCCESS == taskRun.getState().getCurrent());
    }

    private Execution runUntilRetried(ScriptedWorker worker) {
        harness.registerFlow(flow);
        Execution child = Executions.created(flow).withTrigger(
            ExecutionTrigger.builder()
                .id("subflow")
                .type("io.kestra.plugin.core.flow.Subflow")
                .variables(Map.of("executionId", "parent-execution", "taskRunId", "parent-task-run", "taskId", "subflow"))
                .build()
        );
        harness.run(child, worker);
        assertThat(harness).hasExecutionInState(child, State.Type.RETRIED);
        return child;
    }

    private void assertFailedWithoutReplacement(Execution child, List<Trace.Emission> emitted) {
        assertThat(harness).hasExecutionInState(child, State.Type.FAILED);
        assertThat(emitted).map(Trace.Emission::message).filteredOn(SubflowExecutionEnd.class::isInstance)
            .map(SubflowExecutionEnd.class::cast)
            .singleElement()
            .satisfies(end ->
            {
                assertThat(end.parentExecutionId()).isEqualTo("parent-execution");
                assertThat(end.state()).isEqualTo(State.Type.FAILED);
            });
        assertThat(harness.followExecutionEventQueue().emitted()).extracting(FollowExecutionEvent::executionId)
            .as("no execution replaces the retried one").containsOnly(child.getId());
    }
}
