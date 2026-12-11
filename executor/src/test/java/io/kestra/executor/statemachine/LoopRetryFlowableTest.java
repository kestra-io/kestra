package io.kestra.executor.statemachine;

import io.kestra.core.models.executions.ExecutionKilledExecution;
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

        harness.run(created, trackingWorker(runs, Set.of("bad_item"), false));

        assertThat(harness).hasPendingDelays(1);

        harness.tickExecutionDelays(AFTER_ANY_RETRY_DELAY);
        harness.run(List.of(), trackingWorker(runs, Set.of("bad_item"), false));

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

        ScriptedWorker worker = trackingWorker(runs, Set.of("bad"), false);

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

        ScriptedWorker worker = trackingWorker(runs, Set.of("bad1", "bad2"), false);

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

        ScriptedWorker worker = trackingWorker(runs, Set.of("bad"), true);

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

    private ScriptedWorker trackingWorker(Map<String, Integer> runs, Set<String> failingItems, boolean failEveryTime) {
        return task -> {
            Execution subExecution = harness.executionStateStore()
                .findByIdWithoutAcl(task.getTaskRun().getExecutionId());

            String item = subExecution.getLoopRun().value();
            String taskId = task.getTaskRun().getTaskId();

            int attempt = runs.merge(item + ":" + taskId, 1, Integer::sum);

            boolean fails = "call_api".equals(taskId) && failingItems.contains(item) && (failEveryTime || attempt == 1);

            return fails ? Results.failed(task, T0) : Results.success(task, T0);
        };
    }

    @Test
    void shouldScheduleTheRetryAfterTheIntervalFromTheFailedAttempt() {
        FlowWithSource flow = registerFlow("loop-retry-flowable-delay", 1, "[\"bad\"]");
        Execution created = Executions.created(flow);

        harness.run(created, trackingWorker(new HashMap<>(), Set.of("bad"), true));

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

        ScriptedWorker worker = trackingWorker(runs, Set.of("bad"), true);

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
}
