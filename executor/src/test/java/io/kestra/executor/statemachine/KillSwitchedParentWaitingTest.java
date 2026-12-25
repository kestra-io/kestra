package io.kestra.executor.statemachine;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.kestra.core.killswitch.EvaluationType;
import io.kestra.core.models.Label;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.State;
import io.kestra.core.runners.WorkerTask;
import io.kestra.core.runners.WorkerTaskResult;
import io.kestra.executor.testkit.Executions;
import io.kestra.executor.testkit.ExecutorTestHarness;
import io.kestra.executor.testkit.Flows;
import io.kestra.executor.testkit.Results;
import io.kestra.executor.testkit.ScriptedWorker;

import reactor.core.publisher.Flux;

import static io.kestra.executor.testkit.HarnessAssert.assertThat;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;

class KillSwitchedParentWaitingTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    private final ExecutorTestHarness harness = ExecutorTestHarness.create();
    private final AtomicReference<WorkerTask> childTask = new AtomicReference<>();

    @BeforeEach
    void noChildExecutionsToCascadeTheKillTo() {
        doReturn(Flux.empty()).when(harness.executionService()).killSubflowExecutions(any(), any());
        doReturn(List.of()).when(harness.executionService()).killLoopSubExecutions(any(), any());
    }

    @Test
    void shouldCancelTheParentWaitingOnASubflowWhenTheSubflowEnds() {
        Execution parent = runningParent(subflowParent());
        killSwitch(parent, EvaluationType.CANCEL);

        harness.run(List.of(Results.success(childTask.get(), T0)), ScriptedWorker.succeeding(T0));

        assertThat(harness).hasExecutionInState(parent, State.Type.CANCELLED);
        assertThat(harness.executionStateStore().findByIdWithoutAcl(parent.getId()).getLabels()).contains(new Label(Label.KILL_SWITCH, "cancelled"));
    }

    @Test
    void shouldKillTheParentWaitingOnASubflowWhenTheSubflowEnds() {
        Execution parent = runningParent(subflowParent());
        killSwitch(parent, EvaluationType.KILL);

        harness.run(List.of(Results.success(childTask.get(), T0)), ScriptedWorker.succeeding(T0));

        assertThat(harness).hasExecutionInState(parent, State.Type.KILLED);
    }

    @Test
    void shouldCancelTheParentWaitingOnALoopWhenAnIterationEnds() {
        Execution parent = runningParent(loopParent());
        killSwitch(parent, EvaluationType.CANCEL);

        harness.run(List.of(Results.success(childTask.get(), T0)), ScriptedWorker.succeeding(T0));

        assertThat(harness).hasExecutionInState(parent, State.Type.CANCELLED);
    }

    @Test
    void shouldKillTheParentWaitingOnALoopWhenAnIterationEnds() {
        Execution parent = runningParent(loopParent());
        killSwitch(parent, EvaluationType.KILL);

        harness.run(List.of(Results.success(childTask.get(), T0)), ScriptedWorker.succeeding(T0));

        assertThat(harness).hasExecutionInState(parent, State.Type.KILLED);
    }

    private void killSwitch(Execution parent, EvaluationType evaluationType) {
        when(harness.killSwitchService().evaluate(parent.getId())).thenReturn(evaluationType);
        when(harness.killSwitchService().evaluate(argThat((TaskRun taskRun) -> parent.getId().equals(taskRun.getExecutionId())))).thenReturn(evaluationType);
    }

    private Execution runningParent(FlowWithSource parent) {
        harness.registerFlow(parent);
        Execution created = Executions.created(parent);
        harness.run(created, runningChildWorker());
        assertThat(childTask.get()).as("the child task is waiting on its worker").isNotNull();
        return created;
    }

    private FlowWithSource subflowParent() {
        harness.registerFlow(
            Flows.yaml(
                """
                    id: child
                    namespace: io.kestra.tests
                    tasks:
                      - id: work
                        type: io.kestra.plugin.core.log.Log
                        message: work
                    """
            )
        );
        return Flows.yaml(
            """
                id: parent
                namespace: io.kestra.tests
                tasks:
                  - id: subflow_call
                    type: io.kestra.plugin.core.flow.Subflow
                    namespace: io.kestra.tests
                    flowId: child
                    wait: true
                  - id: after
                    type: io.kestra.plugin.core.log.Log
                    message: after
                """
        );
    }

    private FlowWithSource loopParent() {
        return Flows.yaml(
            """
                id: loop_parent
                namespace: io.kestra.tests
                tasks:
                  - id: loop
                    type: io.kestra.plugin.core.flow.Loop
                    values: ["a", "b"]
                    concurrencyLimit: 1
                    tasks:
                      - id: work
                        type: io.kestra.plugin.core.log.Log
                        message: work
                  - id: after
                    type: io.kestra.plugin.core.log.Log
                    message: after
                """
        );
    }

    private ScriptedWorker runningChildWorker() {
        return task ->
        {
            childTask.set(task);
            return new WorkerTaskResult(task.getTaskRun().withState(State.Type.RUNNING));
        };
    }
}
