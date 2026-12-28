package io.kestra.executor.statemachine;

import io.kestra.core.models.executions.ExecutionKilledExecution;
import io.kestra.core.models.executions.LoopExecutionEvent;
import io.kestra.core.runners.ExecutionDelay;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.State;
import io.kestra.executor.testkit.Executions;
import io.kestra.executor.testkit.ExecutorTestHarness;
import io.kestra.executor.testkit.Flows;
import io.kestra.executor.testkit.Results;
import io.kestra.executor.testkit.ScriptedWorker;
import org.mockito.Mockito;

import static io.kestra.executor.testkit.HarnessAssert.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

class LoopRetryFlowableTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant AFTER_ANY_RETRY_DELAY = Instant.parse("2100-01-01T00:00:00Z");

    private final ExecutorTestHarness harness = ExecutorTestHarness.create();

    @Test
    void shouldRestartFailedIterationFromItsFirstTaskWhenRetrySucceeds() {
        FlowWithSource flow = registerFlow("loop-retry-flowable-restart", 1, "[\"ok_item\", \"bad_item\"]");

        Execution created = Executions.created(flow);
        Map<String, Integer> runs = new HashMap<>();

        harness.run(created, trackingWorker(runs, Set.of("bad_item"), 1));

        assertThat(harness).hasPendingDelays(1);

        harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY);
        harness.run(List.of(), trackingWorker(runs, Set.of("bad_item"), 1));

        assertThat(runs)
            .containsEntry("ok_item:log_item", 1)
            .containsEntry("ok_item:call_api", 1)
            .containsEntry("bad_item:log_item", 2)
            .containsEntry("bad_item:call_api", 2);

        assertThat(harness).hasExecutionInState(created, State.Type.SUCCESS);
    }

    @Test
    void shouldContinueRemainingIterationsAfterMiddleIterationFails() {
        FlowWithSource flow = registerFlow("loop-retry-flowable-middle-failure", 2, "[\"a\", \"bad\", \"c\", \"d\"]");

        Execution created = Executions.created(flow);
        Map<String, Integer> runs = new HashMap<>();

        ScriptedWorker worker = trackingWorker(runs, Set.of("bad"), 1);

        harness.run(created, worker);

        assertThat(harness).hasPendingDelays(1);

        harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY);
        harness.run(List.of(), worker);

        assertThat(runs)
            .containsEntry("a:log_item", 1)
            .containsEntry("a:call_api", 1)
            .containsEntry("bad:log_item", 2)
            .containsEntry("bad:call_api", 2)
            .containsEntry("c:log_item", 1)
            .containsEntry("c:call_api", 1)
            .containsEntry("d:log_item", 1)
            .containsEntry("d:call_api", 1);

        assertThat(harness).hasExecutionInState(created, State.Type.SUCCESS);

        harness.executionQueue().emitted().stream()
            .filter(e -> e.getLoopRun() != null)
            .map(Execution::getId)
            .distinct()
            .forEach(
                id -> assertThat(harness.executionStateStore().findByIdWithoutAcl(id).getState().getCurrent())
                    .as("iteration %s", id)
                    .isEqualTo(State.Type.SUCCESS)
            );
    }

    @Test
    void shouldRetryEveryIterationWhenConcurrentIterationsFail() {
        FlowWithSource flow = registerFlow("loop-retry-flowable-concurrent-failures", 2, "[\"bad1\", \"bad2\"]");

        Execution created = Executions.created(flow);
        Map<String, Integer> runs = new HashMap<>();

        ScriptedWorker worker = trackingWorker(runs, Set.of("bad1", "bad2"), 1);

        harness.run(created, worker);

        assertThat(harness).as("concurrent failures schedule one Loop retry").hasPendingDelays(1);

        harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY);
        harness.run(List.of(), worker);

        assertThat(runs)
            .containsEntry("bad1:log_item", 2)
            .containsEntry("bad1:call_api", 2)
            .containsEntry("bad2:log_item", 2)
            .containsEntry("bad2:call_api", 2);

        assertThat(harness).hasExecutionInState(created, State.Type.SUCCESS);
    }

    @Test
    void shouldFailAfterConfiguredLoopRetriesAreExhausted() {
        FlowWithSource flow = registerFlow("loop-retry-flowable-exhausted", 1, "[\"bad\"]");

        Execution created = Executions.created(flow);
        Map<String, Integer> runs = new HashMap<>();

        ScriptedWorker worker = trackingWorker(runs, Set.of("bad"), Integer.MAX_VALUE);

        harness.run(created, worker);

        for (int retry = 1; retry < 3; retry++) {
            assertThat(harness).as("retry %s is scheduled", retry).hasPendingDelays(1);
            harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY.plusSeconds(retry));
            harness.run(List.of(), worker);
        }

        assertThat(runs).containsEntry("bad:log_item", 3).containsEntry("bad:call_api", 3);

        assertThat(harness).hasPendingDelays(0);
        assertThat(harness).hasExecutionInState(created, State.Type.FAILED);
    }

    private FlowWithSource registerFlow(
        String id,
        int concurrencyLimit,
        String values) {
        FlowWithSource flow = Flows.yaml("""
            id: %s
            namespace: io.kestra.tests
            tasks:
              - id: loop
                type: io.kestra.plugin.core.flow.Loop
                concurrencyLimit: %d
                transmitFailed: true
                values: %s
                retry:
                  behavior: RETRY_FLOWABLE
                  type: constant
                  interval: PT1S
                  maxAttempts: 3
                tasks:
                  - id: log_item
                    type: io.kestra.plugin.core.log.Log
                    message: "{{ item.value }}"
                  - id: call_api
                    type: io.kestra.plugin.core.log.Log
                    message: "{{ item.value }}"
            """.formatted(id, concurrencyLimit, values));

        harness.registerFlow(flow).stubLoopSubExecutions();

        return flow;
    }

    private ScriptedWorker trackingWorker(Map<String, Integer> runs, Set<String> failingItems, int failFirstAttempts) {
        return task -> {
            Execution subExecution = harness.executionStateStore()
                .findByIdWithoutAcl(task.getTaskRun().getExecutionId());

            String item = subExecution.getLoopRun().value();
            String taskId = task.getTaskRun().getTaskId();

            int attempt = runs.merge(item + ":" + taskId, 1, Integer::sum);

            boolean fails = "call_api".equals(taskId) && failingItems.contains(item) && attempt <= failFirstAttempts;

            return fails ? Results.failed(task, T0) : Results.success(task, T0);
        };
    }

    @Test
    void shouldScheduleTheRetryAfterTheIntervalFromTheFailedAttempt() {
        FlowWithSource flow = registerFlow("loop-retry-flowable-delay", 1, "[\"bad\"]");
        Execution created = Executions.created(flow);

        harness.run(created, trackingWorker(new HashMap<>(), Set.of("bad"), Integer.MAX_VALUE));

        Instant attemptEnd = harness.executionStateStore().findByIdWithoutAcl(created.getId())
            .findTaskRunsByTaskId("loop").getFirst()
            .getAttempts().getLast().getState().getEndDate().orElseThrow();

        assertThat(harness.executionDelayStateStore().pending()).hasSize(1);
        assertThat(harness.executionDelayStateStore().pending().getFirst().getDate())
            .as("retry fires at least interval (PT1S) after the failed attempt")
            .isAfterOrEqualTo(attemptEnd.plusSeconds(1));
    }

    @Test
    void shouldNotRestartLoopWhenParentExecutionIsKilledBeforeRetryDelayExpires() {
        FlowWithSource flow = registerFlow("loop-retry-flowable-killed", 1, "[\"bad\"]");
        Execution created = Executions.created(flow);
        Map<String, Integer> runs = new HashMap<>();

        ScriptedWorker worker = trackingWorker(runs, Set.of("bad"), Integer.MAX_VALUE);

        harness.run(created, worker);

        assertThat(harness).hasPendingDelays(1);

        Map<String, Integer> runsBeforeRetry = new HashMap<>(runs);

        harness.executionKilledExecutionMessageHandler().handle(
            ExecutionKilledExecution.builder()
                .executionId(created.getId())
                .executionState(State.Type.KILLED)
                .isOnKillCascade(false)
                .build()
        ).orElseThrow();

        assertThat(harness).hasExecutionInState(created, State.Type.KILLED);

        harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY);
        harness.run(List.of(), worker);

        assertThat(harness).hasPendingDelays(0);
        assertThat(harness).hasExecutionInState(created, State.Type.KILLED);
        assertThat(runs).isEqualTo(runsBeforeRetry);
    }

    @Test
    void shouldRestartFailedIterationEvenWhenTheRepositoryIndexLags() {
        FlowWithSource flow = registerFlow("loop-retry-flowable-lagging-index", 1, "[\"bad\"]");

        Mockito.doReturn(List.of()).when(harness.executionRepository())
            .findLoopSubExecutions(Mockito.any(), Mockito.any(), Mockito.any());

        Execution created = Executions.created(flow);
        Map<String, Integer> runs = new HashMap<>();
        ScriptedWorker worker = trackingWorker(runs, Set.of("bad"), 1);

        harness.run(created, worker);
        harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY);
        harness.run(List.of(), worker);

        assertThat(runs).containsEntry("bad:log_item", 2).containsEntry("bad:call_api", 2);
        assertThat(harness).hasExecutionInState(created, State.Type.SUCCESS);
    }

    @Test
    void shouldRetryAgainWhenNoFailedIterationCanBeFound() {
        FlowWithSource flow = registerFlow("loop-retry-flowable-nothing-to-restart", 1, "[\"bad\"]");
        Execution created = Executions.created(flow);
        Map<String, Integer> runs = new HashMap<>();
        ScriptedWorker worker = trackingWorker(runs, Set.of("bad"), Integer.MAX_VALUE);

        harness.run(created, worker);
        assertThat(harness).hasPendingDelays(1);

        // the retry is pending: make the failed iteration unfindable
        Execution iteration = harness.executionQueue().emitted().stream()
            .filter(e -> e.getLoopRun() != null)
            .findFirst().orElseThrow();
        harness.executionStateStore().save(
            harness.executionStateStore().findByIdWithoutAcl(iteration.getId()).withState(State.Type.SUCCESS)
        );

        harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY);
        harness.run(List.of(), worker);

        assertThat(harness).as("another attempt is scheduled instead of failing the Loop").hasPendingDelays(1);
        assertThat(harness.stateOf(created)).isNotEqualTo(State.Type.FAILED);
    }

    @Test
    void shouldRetryAgainWhenNoFailedIterationCanBeFoundThenFailOnceRetriesAreExhausted() {
        FlowWithSource flow = registerFlow("loop-retry-flowable-nothing-to-restart", 1, "[\"bad\"]");
        Execution created = Executions.created(flow);
        Map<String, Integer> runs = new HashMap<>();
        ScriptedWorker worker = trackingWorker(runs, Set.of("bad"), Integer.MAX_VALUE);

        harness.run(created, worker);
        assertThat(harness).hasPendingDelays(1);

        // the retry is pending: make the failed iteration unfindable (the fallback query reads the same store)
        Execution iteration = harness.executionQueue().emitted().stream()
            .filter(e -> e.getLoopRun() != null)
            .findFirst().orElseThrow();
        harness.executionStateStore().save(
            harness.executionStateStore().findByIdWithoutAcl(iteration.getId()).withState(State.Type.SUCCESS)
        );

        // nothing to restart, so another attempt must be scheduled instead of failing the Loop
        harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY);
        harness.run(List.of(), worker);

        assertThat(harness).as("another attempt is scheduled instead of failing the Loop").hasPendingDelays(1);
        assertThat(harness.stateOf(created)).isNotEqualTo(State.Type.FAILED);
        assertThat(harness).hasExecutionInState(created, State.Type.RETRYING);

        // retries must stop (maxAttempts is 3), not go on forever
        for (int round = 1; round <= 4 && harness.executionDelayStateStore().pending().size() > 0; round++) {
            harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY.plusSeconds(round));
            harness.run(List.of(), worker);
        }

        assertThat(harness).as("retries are bounded").hasPendingDelays(0);
        assertThat(harness).hasExecutionInState(created, State.Type.FAILED);
        assertThat(runs).as("no iteration was restarted").containsEntry("bad:log_item", 1);
    }

    @Test
    void shouldCountOnlyTheSuccessfulAttemptInTheLoopStatistic() {
        FlowWithSource flow = registerFlow("loop-retry-flowable-statistic", 1, "[\"bad\"]");
        Execution created = Executions.created(flow);
        ScriptedWorker worker = trackingWorker(new HashMap<>(), Set.of("bad"), 2);

        harness.run(created, worker);
        for (int round = 0; round < 2; round++) {
            harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY.plusSeconds(round));
            harness.run(List.of(), worker);
        }

        assertThat(harness).hasExecutionInState(created, State.Type.SUCCESS);

        Execution finished = harness.executionStateStore().findByIdWithoutAcl(created.getId());
        assertThat(finished.getMetadata().getTaskRunStatistic().count())
            .as("only the successful attempt (log_item + call_api) counts")
            .isEqualTo(2);
    }

    @Test
    void shouldIgnoreALateFailedEventOfAnIterationThatWasAlreadyRestarted() {
        FlowWithSource flow = registerFlow("loop-retry-flowable-late-event", 1, "[\"bad\"]");
        Execution created = Executions.created(flow);
        ScriptedWorker worker = trackingWorker(new HashMap<>(), Set.of("bad"), 1);

        harness.run(created, worker);
        harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY);
        harness.run(List.of(), worker);
        assertThat(harness).hasExecutionInState(created, State.Type.SUCCESS);

        Execution iteration = harness.executionQueue().emitted().stream()
            .filter(e -> e.getLoopRun() != null)
            .findFirst().orElseThrow();
        long failureLogsBefore = harness.logs().stream()
            .filter(log -> log.getMessage() != null && log.getMessage().contains("ended in FAILED"))
            .count();

        harness.step(new LoopExecutionEvent(iteration.getLoopRun(), iteration.getId(), State.Type.FAILED, null, null));

        long failureLogsAfter = harness.logs().stream()
            .filter(log -> log.getMessage() != null && log.getMessage().contains("ended in FAILED"))
            .count();
        assertThat(failureLogsAfter).as("the stale event is ignored").isEqualTo(failureLogsBefore);
        assertThat(harness).hasExecutionInState(created, State.Type.SUCCESS);
        assertThat(harness).hasPendingDelays(0);
    }

    @Test
    void shouldIgnoreAnExpiredRetryDelayOfAMissingTaskRun() {
        FlowWithSource flow = registerFlow("loop-retry-flowable-stale-delay", 1, "[\"bad\"]");
        Execution created = Executions.created(flow);
        Map<String, Integer> runs = new HashMap<>();
        ScriptedWorker worker = trackingWorker(runs, Set.of("bad"), Integer.MAX_VALUE);

        harness.run(created, worker);
        assertThat(harness).hasPendingDelays(1);
        Map<String, Integer> runsBefore = new HashMap<>(runs);

        // a leftover delay pointing to a task run that no longer exists
        harness.executionDelayStateStore().save(
            ExecutionDelay.builder()
                .taskRunId("does-not-exist")
                .executionId(created.getId())
                .date(T0)
                .state(State.Type.RUNNING)
                .delayType(ExecutionDelay.DelayType.RESTART_FLOWABLE)
                .build()
        );

        // only the stale delay is due: the real retry date is later than T0 + 1s
        harness.tickExecutionDelays(T0.plusSeconds(1));
        harness.run(List.of(), worker);

        assertThat(runs).as("nothing was restarted").isEqualTo(runsBefore);
        assertThat(harness).as("only the real retry delay is left").hasPendingDelays(1);
        assertThat(harness).hasExecutionInState(created, State.Type.RETRYING);
    }

    @Test
    void shouldIgnoreADuplicateFailedEventWhileTheRetryIsPending() {
        FlowWithSource flow = registerFlow("loop-retry-flowable-duplicate-event", 1, "[\"bad\"]");
        Execution created = Executions.created(flow);
        ScriptedWorker worker = trackingWorker(new HashMap<>(), Set.of("bad"), 1);

        harness.run(created, worker);
        Execution iteration = harness.executionQueue().emitted().stream()
            .filter(e -> e.getLoopRun() != null)
            .findFirst().orElseThrow();

        harness.step(new LoopExecutionEvent(iteration.getLoopRun(), iteration.getId(), State.Type.FAILED, null, null));
        harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY);
        harness.run(List.of(), worker);

        assertThat(harness).hasExecutionInState(created, State.Type.SUCCESS);
    }

    @Test
    void shouldIgnoreADuplicateSuccessEventWhileTheRetryIsPending() {
        FlowWithSource flow = registerFlow("loop-retry-flowable-duplicate-success", 1, "[\"ok\", \"bad\"]");
        Execution created = Executions.created(flow);
        ScriptedWorker worker = trackingWorker(new HashMap<>(), Set.of("bad"), 1);

        harness.run(created, worker);
        Execution succeeded = harness.executionQueue().emitted().stream()
            .filter(e -> e.getLoopRun() != null && "ok".equals(e.getLoopRun().value()))
            .findFirst().orElseThrow();

        harness.step(new LoopExecutionEvent(succeeded.getLoopRun(), succeeded.getId(), State.Type.SUCCESS, null, null));
        harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY);
        harness.run(List.of(), worker);

        assertThat(harness).hasExecutionInState(created, State.Type.SUCCESS);
    }
}
