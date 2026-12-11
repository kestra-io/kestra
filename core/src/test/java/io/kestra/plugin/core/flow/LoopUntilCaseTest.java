package io.kestra.plugin.core.flow;

import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.concurrent.TimeoutException;

import io.kestra.core.exceptions.InternalException;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.State;
import io.kestra.core.queues.QueueException;
import io.kestra.core.runners.TestRunnerUtils;
import io.kestra.core.services.TaskOutputService;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import static org.assertj.core.api.Assertions.assertThat;

@Singleton
public class LoopUntilCaseTest {

    @Inject
    protected TestRunnerUtils runnerUtils;

    @Inject
    private TaskOutputService taskOutputService;

    public void waitforMaxDuration(String tenantId) throws TimeoutException, QueueException {
        Execution execution = runnerUtils.runOne(tenantId, "io.kestra.tests", "waitfor-max-duration");
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);

        TaskRun parentTaskRun = execution.findTaskRunsByTaskId("waitfor").getFirst();
        State.History creationHistory = parentTaskRun.getState().getHistories().getFirst();
        State.History failureHistory = parentTaskRun.getState().getHistories().getLast();
        assertThat(creationHistory.getDate().plus(5, ChronoUnit.SECONDS)).isBefore(failureHistory.getDate());
    }

    public void maxDurationWithRunningChild(String tenantId) throws TimeoutException, QueueException {
        // the cancelled child reports back from the worker after the loop ended, so wait for every task run to terminate
        Execution execution = runnerUtils.runOneUntil(
            tenantId, "io.kestra.tests", "loopuntil-max-duration-running-child", null, null, Duration.ofSeconds(30),
            e -> e.getState().isTerminated() && e.getTaskRunList().stream().allMatch(taskRun -> taskRun.getState().isTerminated())
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("loop").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("slow_child").getFirst().getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        // the child sleeps for 1 minute, the loop must end at its 3 seconds maxDuration instead
        assertThat(execution.getState().getDurationOrComputeIt()).isLessThan(Duration.ofSeconds(30));
    }

    public void maxDurationWithRunningChildContinue(String tenantId) throws TimeoutException, QueueException {
        // the cancelled child reports back from the worker after the loop ended, so wait for every task run to terminate
        Execution execution = runnerUtils.runOneUntil(
            tenantId, "io.kestra.tests", "loopuntil-max-duration-running-child-continue", null, null, Duration.ofSeconds(30),
            e -> e.getState().isTerminated() && e.getTaskRunList().stream().allMatch(taskRun -> taskRun.getState().isTerminated())
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("loop").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("slow_child").getFirst().getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(execution.findTaskRunsByTaskId("after_loop").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.getState().getDurationOrComputeIt()).isLessThan(Duration.ofSeconds(30));
    }

    public void maxDurationWithRetryingChild(String tenantId) throws TimeoutException, QueueException {
        Execution execution = runnerUtils.runOneUntil(
            tenantId, "io.kestra.tests", "loopuntil-max-duration-retrying-child", null, null, Duration.ofSeconds(30),
            e -> e.getState().isTerminated() && e.getTaskRunList().stream().allMatch(taskRun -> taskRun.getState().isTerminated())
        );

        // the child waits 1 minute for its retry: it is cancelled at the loop's maxDuration and its retry never runs
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("loop").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("retrying_child").getFirst().getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(execution.findTaskRunsByTaskId("after_loop").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
    }

    @SuppressWarnings("unchecked")
    public void waitforMultipleTasks(String tenantId) throws TimeoutException, QueueException, io.kestra.core.exceptions.InternalException {
        Execution execution = runnerUtils.runOne(tenantId, "io.kestra.tests", "waitfor-multiple-tasks");

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        assertThat(taskOutputService.getOutputs(execution.getTaskRunList().getFirst())).isNotNull();
        assertThat((Integer) taskOutputService.getOutputs(execution.getTaskRunList().getFirst()).get("iterationCount")).isEqualTo(3);
        Map<String, Object> values = (Map<String, Object>) taskOutputService.getOutputs(execution.getTaskRunList().getLast()).get("values");
        assertThat(values.get("count")).isEqualTo("4");

        // taskRunList only keeps the last of the 3 iterations (2 tasks each); the other 2 iterations'
        // 4 task runs are accumulated on the execution metadata instead of being lost from statistics
        assertThat(execution.getTaskRunList()).hasSize(3);
        assertThat(execution.getMetadata().getTaskRunStatistic()).isNotNull();
        assertThat(execution.getMetadata().getTaskRunStatistic().count()).isEqualTo(4);
    }

    public void waitforNestedThreeLevels(String tenantId) throws TimeoutException, QueueException, io.kestra.core.exceptions.InternalException {
        Execution execution = runnerUtils.runOne(tenantId, "io.kestra.tests", "waitfor-nested", Duration.ofSeconds(60));

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        // Outer loop ran all 3 iterations
        TaskRun loop1 = execution.findTaskRunsByTaskId("loop_1").getFirst();
        assertThat((Integer) taskOutputService.getOutputs(loop1).get("iterationCount")).isEqualTo(3);
        // The `iteration` field of the last loop_3_log encodes how deeply the outer loops reset.
        // With the bug (stale outputs not cleaned), loop_3 exits after 1 inner iteration giving iteration=3.
        // With the fix (all descendants removed on outer-loop reset), loop_3 runs 3 inner iterations each
        // time giving iteration=6, confirming the inner loops properly restarted from scratch.
        TaskRun lastLoop3Log = execution.findTaskRunsByTaskId("loop_3_log").getFirst();
        assertThat(lastLoop3Log.getIteration()).isEqualTo(6);
    }

    public void loopUntilFailedFlowable(String tenantId) throws QueueException, TimeoutException, InternalException {
        Execution execution = runnerUtils.runOne(tenantId, "io.kestra.tests", "loopuntil-failed-flowable");

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat((Integer) taskOutputService.getOutputs(execution.getTaskRunList().getFirst()).get("iterationCount")).isEqualTo(1);
    }
}
