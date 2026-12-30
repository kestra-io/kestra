package io.kestra.plugin.core.flow;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.ExecuteFlow;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.junit.annotations.LoadFlows;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.State;
import io.kestra.core.queues.QueueException;
import io.kestra.core.runners.FlowInputOutput;
import io.kestra.core.runners.TestRunnerUtils;

import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;

@KestraTest(startRunner = true)
class ParallelTest {
    @Inject
    protected TestRunnerUtils runnerUtils;

    @Inject
    private FlowInputOutput flowIO;

    @Test
    @ExecuteFlow("flows/valids/parallel.yaml")
    void parallel(Execution execution) {
        assertThat(execution.getTaskRunList()).hasSize(8);
    }

    @Test
    @ExecuteFlow("flows/valids/parallel-nested.yaml")
    void parallelNested(Execution execution) {
        assertThat(execution.getTaskRunList()).hasSize(11);
    }

    @Test
    @ExecuteFlow("flows/valids/parallel-invalid-concurrent.yaml")
    void parallelWithNegativeConcurrentShouldFailExecution(Execution execution) {
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("parallel").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    // https://github.com/kestra-io/kestra/issues/20533: an unresolvable concurrent expression used to be
    // swallowed by the executor and the execution stayed RUNNING forever.
    @Test
    @ExecuteFlow("flows/valids/parallel-broken-concurrent.yaml")
    void shouldFailParallelWhenConcurrentExpressionCannotBeResolved(Execution execution) {
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("parallel").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    @Test
    @LoadFlows({ "flows/valids/finally-parallel.yaml" })
    void errors() throws QueueException, TimeoutException {
        Execution execution = runnerUtils.runOne(
            MAIN_TENANT,
            "io.kestra.tests", "finally-parallel", null,
            (flow, execution1) -> flowIO.readExecutionInputs(flow, execution1, Map.of("failed", true)),
            Duration.ofSeconds(60)
        );

        assertThat(execution.getTaskRunList()).hasSize(10);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("ko").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("a1").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("a2").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("e1").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("e2").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("a2").getFirst().getState().getStartDate().isAfter(execution.findTaskRunsByTaskId("a1").getFirst().getState().getEndDate().orElseThrow()))
            .isTrue();
        assertThat(execution.findTaskRunsByTaskId("e2").getFirst().getState().getStartDate().isAfter(execution.findTaskRunsByTaskId("e1").getFirst().getState().getEndDate().orElseThrow()))
            .isTrue();
    }

    @Test
    @ExecuteFlow("flows/valids/parallel-fail-with-flowable.yaml")
    void parallelFailWithFlowable(Execution execution) {
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.getTaskRunList()).hasSize(5);
        // all tasks must be terminated except the Sleep that will ends later as everything is concurrent
        execution.getTaskRunList().stream()
            .filter(taskRun -> !"sleep".equals(taskRun.getTaskId()))
            .forEach(run -> assertThat(run.getState().isTerminated()).isTrue());
    }

    @Test
    @ExecuteFlow("flows/valids/parallel-disabled-tasks.yaml")
    void parallelDisabledTasks(Execution execution) {
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.getTaskRunList()).hasSize(7);
    }

    @Test
    @LoadFlows({ "flows/valids/parallel-fail-fast-cancelled.yaml" })
    void parallelFailFastCancelled() throws QueueException, TimeoutException {
        Execution execution = runnerUtils.runOneUntil(
            MAIN_TENANT,
            "io.kestra.tests", "parallel-fail-fast-cancelled", null, null, Duration.ofSeconds(20),
            this::allTaskRunsTerminated
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("parallel").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("fails_fast").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        // the sibling must be cancelled quickly instead of running its full PT10S duration
        assertThat(execution.findTaskRunsByTaskId("sleep").getFirst().getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
    }

    @Test
    @LoadFlows({ "flows/valids/parallel-fail-fast-failed.yaml" })
    void parallelFailFastFailed() throws QueueException, TimeoutException {
        Execution execution = runnerUtils.runOneUntil(
            MAIN_TENANT,
            "io.kestra.tests", "parallel-fail-fast-failed", null, null, Duration.ofSeconds(20),
            this::allTaskRunsTerminated
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("parallel").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("sleep").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    @Test
    @LoadFlows({ "flows/valids/parallel-fail-fast-errors.yaml" })
    void parallelFailFastErrors() throws QueueException, TimeoutException {
        Execution execution = runnerUtils.runOneUntil(
            MAIN_TENANT,
            "io.kestra.tests", "parallel-fail-fast-errors", null, null, Duration.ofSeconds(20),
            this::allTaskRunsTerminated
        );

        // fail-fast cancellation must not turn into an execution-level KILL: errors/finally still run
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("sleep").getFirst().getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(execution.findTaskRunsByTaskId("e1").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("f1").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
    }

    @Test
    @LoadFlows({ "flows/valids/parallel-fail-fast-nested.yaml" })
    void parallelFailFastNested() throws QueueException, TimeoutException {
        Execution execution = runnerUtils.runOneUntil(
            MAIN_TENANT,
            "io.kestra.tests", "parallel-fail-fast-nested", null, null, Duration.ofSeconds(20),
            this::allTaskRunsTerminated
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("sequence").getFirst().getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        // sleep2 must never start: the nested Sequential must not proceed to its next task once
        // its own task run is KILLING, even though sleep1 (if it started at all) ends CANCELLED,
        // not FAILED
        assertThat(execution.findTaskRunsByTaskId("sleep2")).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/parallel-fail-fast-invalid.yaml" })
    void shouldFailParallelWhenOnChildFailureIsInvalid() throws QueueException, TimeoutException {
        Execution execution = runnerUtils.runOneUntil(
            MAIN_TENANT,
            "io.kestra.tests", "parallel-fail-fast-invalid", null, null, Duration.ofSeconds(20),
            this::allTaskRunsTerminated
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("parallel").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    @Test
    @LoadFlows({ "flows/valids/parallel-continue-sequential.yaml" })
    void shouldKeepSequentialBranchRunningWhenSiblingFailsWithContinue() throws QueueException, TimeoutException {
        Execution execution = runnerUtils.runOneUntil(
            MAIN_TENANT,
            "io.kestra.tests", "parallel-continue-sequential", null, null, Duration.ofSeconds(20),
            this::allTaskRunsTerminated
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("fail_now").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("branch").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("step_1").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("step_2").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("single").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("parallel").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    private boolean allTaskRunsTerminated(Execution execution) {
        return execution.getState().isTerminated()
            && execution.getTaskRunList() != null
            && execution.getTaskRunList().stream().allMatch(taskRun -> taskRun.getState().isTerminated());
    }
}
