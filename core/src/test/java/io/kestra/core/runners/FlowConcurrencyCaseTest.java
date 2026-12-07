package io.kestra.core.runners;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import org.awaitility.core.ConditionTimeoutException;
import org.slf4j.event.Level;

import io.kestra.core.executor.command.ExecutionCommand;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.flows.State.History;
import io.kestra.core.models.flows.State.Type;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.repositories.ConcurrencyLimitRepositoryInterface;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.repositories.LogDataStoreInterface;
import io.kestra.core.services.ExecutionService;
import io.kestra.core.utils.Await;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

@Singleton
public class FlowConcurrencyCaseTest {

    public static final String NAMESPACE = "io.kestra.tests";

    @Inject
    protected TestRunnerUtils runnerUtils;

    @Inject
    private FlowRepositoryInterface flowRepository;

    @Inject
    private ExecutionService executionService;

    @Inject
    private ExecutionRepositoryInterface executionRepository;

    @Inject
    private ConcurrencyLimitRepositoryInterface concurrencyLimitRepository;

    @Inject
    private DispatchQueueInterface<ExecutionCommand> executionCommandQueue;

    @Inject
    private LogDataStoreInterface logRepository;

    public void flowConcurrencyCancel(String tenantId) throws TimeoutException, QueueException {
        Execution execution1 = runnerUtils.runOneUntilRunning(tenantId, NAMESPACE, "flow-concurrency-cancel", null, null, Duration.ofSeconds(30));
        try {
            List<Execution> shouldFailExecutions = List.of(
                runnerUtils.runOne(tenantId, NAMESPACE, "flow-concurrency-cancel"),
                runnerUtils.runOne(tenantId, NAMESPACE, "flow-concurrency-cancel")
            );
            assertThat(execution1.getState().isRunning()).isTrue();

            assertThat(shouldFailExecutions.stream().map(Execution::getState).map(State::getCurrent)).allMatch(Type.CANCELLED::equals);
            for (Execution execution : shouldFailExecutions) {
                Await.await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                    assertThat(logRepository.findByExecutionId(tenantId, execution.getId(), Level.WARN))
                        .anySatisfy(log -> {
                            assertThat(log.getLevel()).isEqualTo(Level.WARN);
                            assertThat(log.getTaskId()).isNull();
                            assertThat(log.getMessage()).isEqualTo("Execution is CANCELLED due to concurrency limit exceeded.");
                        })
                );
            }
        } finally {
            runnerUtils.killExecution(execution1);
        }
    }

    public void flowConcurrencyFail(String tenantId) throws TimeoutException, QueueException {
        Execution execution1 = runnerUtils.runOneUntilRunning(tenantId, NAMESPACE, "flow-concurrency-fail", null, null, Duration.ofSeconds(30));
        try {
            List<Execution> shouldFailExecutions = List.of(
                runnerUtils.runOne(tenantId, NAMESPACE, "flow-concurrency-fail"),
                runnerUtils.runOne(tenantId, NAMESPACE, "flow-concurrency-fail")
            );

            assertThat(execution1.getState().isRunning()).isTrue();
            assertThat(shouldFailExecutions.stream().map(Execution::getState).map(State::getCurrent)).allMatch(State.Type.FAILED::equals);
        } finally {
            runnerUtils.killExecution(execution1);
        }
    }

    public void flowConcurrencyQueue(String tenantId) throws QueueException {
        Execution execution1 = runnerUtils.runOneUntilRunning(tenantId, NAMESPACE, "flow-concurrency-queue", null, null, Duration.ofSeconds(30));
        Flow flow = flowRepository
            .findById(tenantId, NAMESPACE, "flow-concurrency-queue", Optional.empty())
            .orElseThrow();
        Execution execution2 = Execution.newExecution(flow, null, null, Optional.empty());
        Execution executionResult2 = runnerUtils.emitAndAwaitExecution(e -> e.getState().getCurrent().equals(Type.SUCCESS), execution2);
        Execution executionResult1 = runnerUtils.awaitExecution(e -> e.getState().getCurrent().equals(Type.SUCCESS), execution1);

        assertThat(execution1.getState().isRunning()).isTrue();
        assertThat(execution2.getState().getCurrent()).isEqualTo(State.Type.CREATED);

        assertThat(executionResult1.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(executionResult2.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(executionResult2.getState().getHistories().getFirst().getState()).isEqualTo(State.Type.CREATED);
        assertThat(executionResult2.getState().getHistories().get(1).getState()).isEqualTo(State.Type.QUEUED);
        assertThat(executionResult2.getState().getHistories().get(2).getState()).isEqualTo(State.Type.RUNNING);
    }

    public void flowConcurrencyQueueLimit(String tenantId) throws QueueException {
        Execution execution1 = runnerUtils.runOneUntilRunning(tenantId, NAMESPACE, "flow-concurrency-queue-limit", null, null, Duration.ofSeconds(30));
        Flow flow = flowRepository
            .findById(tenantId, NAMESPACE, "flow-concurrency-queue-limit", Optional.empty())
            .orElseThrow();
        Execution execution2 = runnerUtils.emitAndAwaitExecution(e -> e.getState().getCurrent().equals(Type.QUEUED), Execution.newExecution(flow, null, null, Optional.empty()));
        Execution execution3 = runnerUtils.emitAndAwaitExecution(e -> e.getState().getCurrent().equals(Type.CANCELLED), Execution.newExecution(flow, null, null, Optional.empty()));

        Execution executionResult1 = runnerUtils.awaitExecution(e -> e.getState().getCurrent().equals(Type.SUCCESS), execution1);
        Execution executionResult2 = runnerUtils.awaitExecution(e -> e.getState().getCurrent().equals(Type.SUCCESS), execution2);

        assertThat(executionResult1.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(executionResult2.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(executionResult2.getState().getHistories().getFirst().getState()).isEqualTo(State.Type.CREATED);
        assertThat(executionResult2.getState().getHistories().get(1).getState()).isEqualTo(State.Type.QUEUED);
        assertThat(executionResult2.getState().getHistories().get(2).getState()).isEqualTo(State.Type.RUNNING);
        assertThat(execution3.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(execution3.getState().getHistories()).extracting(State.History::getState).containsExactly(State.Type.CREATED, State.Type.CANCELLED);
        Await.await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
            assertThat(logRepository.findByExecutionId(tenantId, execution3.getId(), Level.WARN))
                .anySatisfy(log -> {
                    assertThat(log.getLevel()).isEqualTo(Level.WARN);
                    assertThat(log.getTaskId()).isNull();
                    assertThat(log.getMessage()).isEqualTo("Execution is CANCELLED due to concurrency queue limit reached (1/1).");
                })
        );
    }

    public void flowConcurrencyQueuePause(String tenantId) throws QueueException {
        Execution execution1 = runnerUtils.runOneUntilPaused(tenantId, NAMESPACE, "flow-concurrency-queue-pause");
        Flow flow = flowRepository
            .findById(tenantId, NAMESPACE, "flow-concurrency-queue-pause", Optional.empty())
            .orElseThrow();
        Execution execution2 = Execution.newExecution(flow, null, null, Optional.empty());
        Execution secondExecutionResult = runnerUtils.emitAndAwaitExecution(e -> e.getState().getCurrent().equals(Type.SUCCESS), execution2);
        Execution firstExecutionResult = runnerUtils.awaitExecution(e -> e.getState().getCurrent().equals(Type.SUCCESS), execution1);

        assertThat(firstExecutionResult.getId()).isEqualTo(execution1.getId());
        assertThat(firstExecutionResult.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(secondExecutionResult.getId()).isEqualTo(execution2.getId());
        assertThat(secondExecutionResult.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(secondExecutionResult.getState().getHistories().getFirst().getState()).isEqualTo(State.Type.CREATED);
        assertThat(secondExecutionResult.getState().getHistories().get(1).getState()).isEqualTo(State.Type.QUEUED);
        assertThat(secondExecutionResult.getState().getHistories().get(2).getState()).isEqualTo(State.Type.RUNNING);
    }

    public void flowConcurrencyCancelPause(String tenantId) throws QueueException {
        Execution execution1 = runnerUtils.runOneUntilPaused(tenantId, NAMESPACE, "flow-concurrency-cancel-pause");
        Flow flow = flowRepository
            .findById(tenantId, NAMESPACE, "flow-concurrency-cancel-pause", Optional.empty())
            .orElseThrow();
        Execution execution2 = Execution.newExecution(flow, null, null, Optional.empty());
        Execution secondExecutionResult = runnerUtils.emitAndAwaitExecution(e -> e.getState().getCurrent().equals(Type.CANCELLED), execution2);
        Execution firstExecutionResult = runnerUtils.awaitExecution(e -> e.getState().getCurrent().equals(Type.SUCCESS), execution1);

        assertThat(firstExecutionResult.getId()).isEqualTo(execution1.getId());
        assertThat(firstExecutionResult.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(secondExecutionResult.getId()).isEqualTo(execution2.getId());
        assertThat(secondExecutionResult.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(secondExecutionResult.getState().getHistories().getFirst().getState()).isEqualTo(State.Type.CREATED);
        assertThat(secondExecutionResult.getState().getHistories().get(1).getState()).isEqualTo(State.Type.CANCELLED);
    }

    public void flowConcurrencyQueueRestarted(String tenantId) throws Exception {
        Execution execution1 = runnerUtils.runOneUntilRunning(
            tenantId, NAMESPACE,
            "flow-concurrency-queue-fail", null, null, Duration.ofSeconds(30)
        );
        Flow flow = flowRepository
            .findById(tenantId, NAMESPACE, "flow-concurrency-queue-fail", Optional.empty())
            .orElseThrow();
        Execution execution2 = Execution.newExecution(flow, null, null, Optional.empty());
        runnerUtils.emitAndAwaitExecution(e -> e.getState().getCurrent().equals(Type.RUNNING), execution2);

        // here the first fail and the second is now running.
        // we restart the first one, it should be queued then fail again.
        Execution failedExecution = runnerUtils.awaitExecution(e -> e.getState().getCurrent().equals(Type.FAILED), execution1);
        Execution restarted = executionService.restart(failedExecution, flow, null);
        Execution executionResult1 = runnerUtils.restartExecution(
            e -> e.getState().getHistories().stream().anyMatch(history -> history.getState() == Type.RESTARTED) && e.getState().getCurrent().equals(Type.FAILED),
            restarted
        );
        Execution executionResult2 = runnerUtils.awaitExecution(e -> e.getState().getCurrent().equals(Type.FAILED), execution2);

        assertThat(executionResult1.getState().getCurrent()).isEqualTo(Type.FAILED);
        // it should have been queued after restarted
        List<Type> stateList = executionResult1.getState().getHistories().stream().map(History::getState).toList();
        assertThat(stateList).contains(Type.RESTARTED);
        assertThat(stateList).contains(Type.QUEUED);
        assertThat(executionResult2.getState().getCurrent()).isEqualTo(Type.FAILED);
        assertThat(executionResult2.getState().getHistories().getFirst().getState()).isEqualTo(State.Type.CREATED);
        assertThat(executionResult2.getState().getHistories().get(1).getState()).isEqualTo(State.Type.QUEUED);
        assertThat(executionResult2.getState().getHistories().get(2).getState()).isEqualTo(State.Type.RUNNING);
    }

    public void flowConcurrencyFailRestarted(String tenantId) throws Exception {
        // a failed execution: its last task fails on its first attempt only, so a restart that runs would succeed
        Execution failed = runnerUtils.runOne(tenantId, NAMESPACE, "flow-concurrency-fail-restarted");
        assertThat(failed.getState().getCurrent()).isEqualTo(Type.FAILED);
        Flow flow = flowRepository
            .findById(tenantId, NAMESPACE, "flow-concurrency-fail-restarted", Optional.empty())
            .orElseThrow();
        Execution running = runnerUtils.runOneUntilRunning(
            tenantId, NAMESPACE, "flow-concurrency-fail-restarted", null,
            (f, e) -> Map.of("sleep", "PT30S"), Duration.ofSeconds(30)
        );
        try {
            // restarted while the only slot is taken: the gate must fail it instead of running it
            Execution restarted = runnerUtils.restartExecution(
                e -> e.getState().getHistories().stream().anyMatch(history -> history.getState() == Type.RESTARTED) && e.getState().isTerminated(),
                executionService.restart(failed, flow, null)
            );

            assertThat(restarted.getState().getHistories().stream().map(History::getState).toList()).endsWith(Type.RESTARTED, Type.FAILED);
            assertThat(restarted.findTaskRunsByTaskId("fail-first-attempt").getFirst().getAttempts()).hasSize(1);
            assertThat(restarted.getTaskRunList()).allSatisfy(taskRun -> assertThat(taskRun.getState().isTerminated()).isTrue());
            assertThat(restarted.findTaskRunsByTaskId("fail-first-attempt").getFirst().getState().getCurrent()).isEqualTo(Type.FAILED);
            // and the rejected restart must not give back the slot held by the running execution
            Await.await()
                .during(Duration.ofSeconds(2))
                .atMost(Duration.ofSeconds(5))
                .until(() -> concurrencyLimitRepository.findById(tenantId, NAMESPACE, "flow-concurrency-fail-restarted").orElseThrow().getRunning() == 1);
        } finally {
            runnerUtils.killExecution(running);
        }
    }

    public void flowConcurrencyQueueReplayedAfterSuccess(String tenantId) throws Exception {
        // a successful execution: it gave its slot back when it ended
        Execution succeeded = runnerUtils.runOne(tenantId, NAMESPACE, "flow-concurrency-queue-forced");
        assertThat(succeeded.getState().getCurrent()).isEqualTo(Type.SUCCESS);
        Flow flow = flowRepository
            .findById(tenantId, NAMESPACE, "flow-concurrency-queue-forced", Optional.empty())
            .orElseThrow();
        Execution running = runnerUtils.runOneUntilRunning(
            tenantId, NAMESPACE, "flow-concurrency-queue-forced", null,
            (f, e) -> Map.of("sleep", "PT30S"), Duration.ofSeconds(30)
        );
        Execution replay = executionService.replay(succeeded, flow, succeeded.findTaskRunsByTaskId("sleep").getFirst().getId(), null, Optional.empty());
        try {
            // replayed from a task while the only slot is taken: it runs again, so it must wait for a slot
            Execution queued = runnerUtils.emitAndAwaitExecution(e -> e.getState().isQueued(), replay);
            assertThat(queued.getState().getHistories().stream().map(History::getState).toList())
                .containsSubsequence(Type.SUCCESS, Type.RESTARTED, Type.QUEUED);
            assertThat(concurrencyLimitRepository.findById(tenantId, NAMESPACE, "flow-concurrency-queue-forced").orElseThrow().getRunning()).isEqualTo(1);
        } finally {
            runnerUtils.killExecution(running);
        }

        // once the slot is given back, the replay takes it and runs
        Execution replayed = runnerUtils.awaitExecution(e -> e.getState().getCurrent() == Type.SUCCESS, replay, Duration.ofSeconds(30));
        assertThat(replayed.getState().getHistories().stream().map(History::getState).toList())
            .containsSubsequence(Type.RESTARTED, Type.QUEUED, Type.RUNNING, Type.SUCCESS);
        Await.await()
            .atMost(Duration.ofSeconds(5))
            .until(() -> concurrencyLimitRepository.findById(tenantId, NAMESPACE, "flow-concurrency-queue-forced").orElseThrow().getRunning() == 0);
    }

    public void flowConcurrencyQueueForced(String tenantId, Function<Execution, ExecutionCommand> force) throws Exception {
        Flow flow = flowRepository
            .findById(tenantId, NAMESPACE, "flow-concurrency-queue-forced", Optional.empty())
            .orElseThrow();
        Execution running = runnerUtils.runOneUntilRunning(
            tenantId, NAMESPACE, "flow-concurrency-queue-forced", null,
            (f, e) -> Map.of("sleep", "PT30S"), Duration.ofSeconds(30)
        );
        Execution forced = runnerUtils.emitAndAwaitExecution(e -> e.getState().isQueued(), Execution.newExecution(flow, null, null, Optional.empty()));
        Execution waiting = runnerUtils.emitAndAwaitExecution(
            e -> e.getState().isQueued(),
            Execution.newExecution(flow, (f, e) -> Map.of("sleep", "PT30S"), null, Optional.empty())
        );
        try {
            // the forced execution bypasses the gate, so it takes no slot
            executionCommandQueue.emit(force.apply(forced));
            runnerUtils.awaitExecution(e -> e.getState().isTerminated(), forced);

            // and its end must not give one back: the other queued execution keeps waiting for the running one
            AtomicReference<String> lastObserved = new AtomicReference<>();
            try {
                Await.await()
                    .during(Duration.ofSeconds(2))
                    .atMost(Duration.ofSeconds(5))
                    .until(() ->
                    {
                        Type waitingState = executionRepository.findById(tenantId, waiting.getId()).orElseThrow().getState().getCurrent();
                        int runningCount = concurrencyLimitRepository.findById(tenantId, NAMESPACE, "flow-concurrency-queue-forced").orElseThrow().getRunning();
                        lastObserved.set("the other queued execution was %s and the running counter %d".formatted(waitingState, runningCount));
                        return waitingState == Type.QUEUED && runningCount == 1;
                    });
            } catch (ConditionTimeoutException e) {
                fail("Expected the other execution to stay QUEUED with a running counter of 1, but " + lastObserved.get());
            }
        } finally {
            runnerUtils.killExecution(waiting);
            runnerUtils.killExecution(running);
        }
    }

    public void flowConcurrencyQueueAfterExecution(String tenantId) throws QueueException {
        Execution execution1 = runnerUtils.runOneUntilRunning(tenantId, NAMESPACE, "flow-concurrency-queue-after-execution", null, null, Duration.ofSeconds(30));
        Flow flow = flowRepository
            .findById(tenantId, NAMESPACE, "flow-concurrency-queue-after-execution", Optional.empty())
            .orElseThrow();
        Execution execution2 = Execution.newExecution(flow, null, null, Optional.empty());
        Execution executionResult2 = runnerUtils.emitAndAwaitExecution(e -> e.getState().getCurrent().equals(Type.SUCCESS), execution2);
        Execution executionResult1 = runnerUtils.awaitExecution(e -> e.getState().getCurrent().equals(Type.SUCCESS), execution1);

        assertThat(executionResult1.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(executionResult2.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(executionResult2.getState().getHistories().getFirst().getState()).isEqualTo(State.Type.CREATED);
        assertThat(executionResult2.getState().getHistories().get(1).getState()).isEqualTo(State.Type.QUEUED);
        assertThat(executionResult2.getState().getHistories().get(2).getState()).isEqualTo(State.Type.RUNNING);
    }

    /**
     * Reproduces GitHub issue #16579: when a parent flow with a concurrency limit of 1 (QUEUE behavior)
     * runs subflows that are killed by an SLA MAX_DURATION/FAIL violation, the duplicate terminal
     * messages produced by the kill must NOT each release a concurrency slot — otherwise more than
     * one parent ends up RUNNING simultaneously.
     */
    public void flowConcurrencySlaFailSubflow(String tenantId) throws QueueException {
        // Run 3 executions: only 1 can be RUNNING at a time; the other 2 are QUEUED.
        // The SLA on the child subflow fires after ~3 s, causing the parent to FAIL.
        // After each parent fails the next queued one must be promoted to RUNNING.
        // At the end, the concurrency counter must be 0 (nothing is running).
        Flow flow = flowRepository
            .findById(tenantId, NAMESPACE, "flow-concurrency-sla-fail-parent", Optional.empty())
            .orElseThrow();

        Execution execution1 = runnerUtils.runOneUntilRunning(tenantId, NAMESPACE, "flow-concurrency-sla-fail-parent", null, null, Duration.ofSeconds(30));
        Execution execution2 = runnerUtils.emitAndAwaitExecution(e -> e.getState().isQueued(), Execution.newExecution(flow, null, null, Optional.empty()));
        Execution execution3 = runnerUtils.emitAndAwaitExecution(e -> e.getState().isQueued(), Execution.newExecution(flow, null, null, Optional.empty()));

        assertThat(execution1.getState().isRunning()).isTrue();
        assertThat(execution2.getState().isQueued()).isTrue();
        assertThat(execution3.getState().isQueued()).isTrue();

        // Wait for all 3 to terminate — SLA will kill the child (FAIL), propagating FAILED to the parent.
        // Use a generous timeout because 3 executions run sequentially, each ~3 s.
        List<Execution> results = runnerUtils.awaitFlowExecutionNumber(3, tenantId, NAMESPACE, "flow-concurrency-sla-fail-parent", Duration.ofSeconds(60));

        // Every execution must have terminated as FAILED because SLA FAIL propagates via transmitFailed.
        assertThat(results).extracting(e -> e.getState().getCurrent())
            .allMatch(State.Type.FAILED::equals);

        // The concurrency counter must be back to 0 — no slot leak.
        assertRunningCounterBackToZero(tenantId, "flow-concurrency-sla-fail-parent");
    }

    /**
     * Reproduces kestra-ee#9200: an execution admitted by the concurrency gate, then terminated by
     * an SLA while still CREATED, has the very state history of an execution the gate rejected.
     * Inferring "it never held a slot" from that shape leaked the slot permanently, and with a
     * limit of 1 every later execution stayed queued — or was cancelled — forever.
     */
    public void flowConcurrencySlaAssertCancel(String tenantId) throws QueueException {
        Flow flow = flowRepository
            .findById(tenantId, NAMESPACE, "flow-concurrency-sla-assert-cancel", Optional.empty())
            .orElseThrow();

        // The SLA assertion is always false, so the execution is cancelled during the very pass
        // that admitted it: it never leaves CREATED.
        Execution execution1 = runnerUtils.emitAndAwaitExecution(
            e -> e.getState().isTerminated(), Execution.newExecution(flow, null, null, Optional.empty()), Duration.ofSeconds(30)
        );
        assertThat(execution1.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);

        // The slot must have been released, so this one is admitted too instead of queueing forever.
        Execution execution2 = runnerUtils.emitAndAwaitExecution(
            e -> e.getState().isTerminated(), Execution.newExecution(flow, null, null, Optional.empty()), Duration.ofSeconds(30)
        );
        assertThat(execution2.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);

        // The decisive assertion: a leaked slot does not show up in the final counter, because the
        // queued execution's own termination spuriously releases the slot it never held and brings
        // the count back to 0. What it cannot hide is that this execution had to wait behind a
        // concurrency slot held by nothing at all.
        assertThat(execution2.getState().getHistories())
            .extracting(history -> history.getState())
            .doesNotContain(State.Type.QUEUED);

        assertRunningCounterBackToZero(tenantId, "flow-concurrency-sla-assert-cancel");
    }

    /**
     * A killed execution of a flow that also declares {@code afterExecution} tasks: those run once
     * the execution state is already terminal, so the KILLING to KILLED cycle is not the one that
     * completes the execution. Keying the release off the entry state alone skipped it entirely and
     * leaked the slot, leaving the queued executions stuck.
     */
    public void flowConcurrencyQueueKilledAfterExecution(String tenantId) throws QueueException {
        Flow flow = flowRepository
            .findById(tenantId, NAMESPACE, "flow-concurrency-queue-killed-after-execution", Optional.empty())
            .orElseThrow();

        Execution execution1 = runnerUtils.runOneUntilRunning(tenantId, NAMESPACE, "flow-concurrency-queue-killed-after-execution", null, null, Duration.ofSeconds(30));
        Execution execution2 = runnerUtils.emitAndAwaitExecution(e -> e.getState().isQueued(), Execution.newExecution(flow, null, null, Optional.empty()));

        assertThat(execution1.getState().isRunning()).isTrue();
        assertThat(execution2.getState().isQueued()).isTrue();

        // Killing the running execution must hand its slot back so the queued one starts.
        runnerUtils.killExecution(execution1);
        Execution runningExecution2 = runnerUtils.awaitExecution(e -> e.getState().isRunning(), execution2, Duration.ofSeconds(30));
        assertThat(runningExecution2.getState().isRunning()).isTrue();

        runnerUtils.killExecution(runningExecution2);
        assertRunningCounterBackToZero(tenantId, "flow-concurrency-queue-killed-after-execution");
    }

    /**
     * The counter decrement is committed in a separate, later transaction than the terminal
     * execution row, so a single read taken right after an execution terminates can race a
     * still-in-flight release. Poll instead, and report the last value observed rather than letting
     * a bare {@link ConditionTimeoutException} hide how many slots leaked.
     */
    private void assertRunningCounterBackToZero(String tenantId, String flowId) {
        AtomicInteger lastObservedRunning = new AtomicInteger(-1);
        try {
            Await.await()
                .atMost(Duration.ofSeconds(10))
                .until(() ->
                {
                    ConcurrencyLimit concurrencyLimit = concurrencyLimitRepository
                        .findById(tenantId, NAMESPACE, flowId)
                        .orElseThrow(() -> new AssertionError("ConcurrencyLimit record must exist after executions ran"));
                    lastObservedRunning.set(concurrencyLimit.getRunning());
                    return concurrencyLimit.getRunning() == 0;
                });
        } catch (ConditionTimeoutException e) {
            fail(
                "Concurrency running counter of '%s' must be 0 after all executions terminate but was %d.".formatted(
                    flowId, lastObservedRunning.get()
                )
            );
        }
    }

    public void flowConcurrencySubflow(String tenantId) throws TimeoutException, QueueException {
        runnerUtils.runOneUntilRunning(tenantId, NAMESPACE, "flow-concurrency-subflow", null, null, Duration.ofSeconds(30));
        runnerUtils.runOne(tenantId, NAMESPACE, "flow-concurrency-subflow");

        List<Execution> subFlowExecs = runnerUtils.awaitFlowExecutionNumber(2, tenantId, NAMESPACE, "flow-concurrency-cancel");
        assertThat(subFlowExecs).extracting(e -> e.getState().getCurrent()).containsExactlyInAnyOrder(Type.SUCCESS, Type.CANCELLED);

        // run another execution to be sure that everything works (purge is correctly done)
        Execution execution3 = runnerUtils.runOne(tenantId, NAMESPACE, "flow-concurrency-subflow");
        assertThat(execution3.getState().getCurrent()).isEqualTo(Type.SUCCESS);
        runnerUtils.awaitFlowExecution(e -> e.getState().getCurrent().equals(Type.SUCCESS), tenantId, NAMESPACE, "flow-concurrency-cancel");
    }

    public void flowConcurrencyParallelSubflowKill(String tenantId) throws QueueException {
        Execution parent = runnerUtils.runOneUntilRunning(tenantId, NAMESPACE, "flow-concurrency-parallel-subflow-kill", null, null, Duration.ofSeconds(30));
        Execution queued = runnerUtils.awaitFlowExecution(e -> e.getState().isQueued(), tenantId, NAMESPACE, "flow-concurrency-parallel-subflow-kill-child");

        runnerUtils.killExecution(parent);
        Execution terminated = runnerUtils.awaitExecution(e -> e.getState().isTerminated(), queued);
        assertThat(terminated.getState().getCurrent()).isEqualTo(State.Type.KILLED);
        assertThat(terminated.getState().getHistories().stream().noneMatch(h -> h.getState() == Type.RUNNING)).isTrue();
        assertThat(terminated.getTaskRunList()).isNull();
    }

    public void flowConcurrencyKilled(String tenantId) throws QueueException {
        Flow flow = flowRepository
            .findById(tenantId, NAMESPACE, "flow-concurrency-queue-killed", Optional.empty())
            .orElseThrow();
        Execution execution1 = runnerUtils.runOneUntilRunning(tenantId, NAMESPACE, "flow-concurrency-queue-killed", null, null, Duration.ofSeconds(30));
        Execution execution2 = runnerUtils.emitAndAwaitExecution(e -> e.getState().getCurrent().equals(Type.QUEUED), Execution.newExecution(flow, null, null, Optional.empty()));
        Execution execution3 = runnerUtils.emitAndAwaitExecution(e -> e.getState().getCurrent().equals(Type.QUEUED), Execution.newExecution(flow, null, null, Optional.empty()));

        try {
            assertThat(execution1.getState().isRunning()).isTrue();
            assertThat(execution2.getState().getCurrent()).isEqualTo(Type.QUEUED);
            assertThat(execution3.getState().getCurrent()).isEqualTo(Type.QUEUED);

            // we kill execution 1, execution 2 should run but not execution 3
            Execution killed = runnerUtils.killExecution(execution1);
            assertThat(killed.getState().getCurrent()).isEqualTo(Type.KILLED);
            assertThat(killed.getState().getHistories().stream().anyMatch(h -> h.getState() == Type.RUNNING)).isTrue();

            // we now check that execution 2 is running
            Execution running = runnerUtils.awaitExecution(e -> e.getState().getCurrent().equals(Type.RUNNING), execution2);
            assertThat(running.getState().getCurrent()).isEqualTo(Type.RUNNING);

            // exec2 is running so the concurrency limit (1) is saturated — exec3 must stay queued
            Await.await()
                .during(Duration.ofMillis(100))
                .atMost(Duration.ofSeconds(5))
                .until(
                    () -> executionRepository.findById(execution3.getTenantId(), execution3.getId())
                        .map(e -> e.getState().isQueued())
                        .orElse(false)
                );
        } finally {
            runnerUtils.killExecution(execution2);
            runnerUtils.killExecution(execution3);
        }
    }

    public void flowConcurrencyQueueKilled(String tenantId) throws QueueException {
        Flow flow = flowRepository
            .findById(tenantId, NAMESPACE, "flow-concurrency-queue-killed", Optional.empty())
            .orElseThrow();
        Execution execution1 = runnerUtils.runOneUntilRunning(tenantId, NAMESPACE, "flow-concurrency-queue-killed", null, null, Duration.ofSeconds(30));
        Execution execution2 = runnerUtils.emitAndAwaitExecution(e -> e.getState().getCurrent().equals(Type.QUEUED), Execution.newExecution(flow, null, null, Optional.empty()));
        Execution execution3 = runnerUtils.emitAndAwaitExecution(e -> e.getState().getCurrent().equals(Type.QUEUED), Execution.newExecution(flow, null, null, Optional.empty()));

        try {
            assertThat(execution1.getState().isRunning()).isTrue();
            assertThat(execution2.getState().getCurrent()).isEqualTo(Type.QUEUED);
            assertThat(execution3.getState().getCurrent()).isEqualTo(Type.QUEUED);

            // we kill execution 2 (queued), execution 3 should not run
            Execution killed = runnerUtils.killExecution(execution2);
            assertThat(killed.getState().getCurrent()).isEqualTo(Type.KILLED);
            assertThat(killed.getState().getHistories().stream().noneMatch(h -> h.getState() == Type.RUNNING)).isTrue();

            // exec1 is still running, exec2 was killed from queue — exec3 must stay queued
            Await.await()
                .during(Duration.ofMillis(100))
                .atMost(Duration.ofSeconds(5))
                .until(
                    () -> executionRepository.findById(execution3.getTenantId(), execution3.getId())
                        .map(e -> e.getState().isQueued())
                        .orElse(false)
                );
        } finally {
            runnerUtils.killExecution(execution1);
            runnerUtils.killExecution(execution3);
        }
    }

    public void flowConcurrencyQueuedProtection(String tenantId) throws QueueException, InterruptedException {
        Execution execution1 = runnerUtils.runOneUntilRunning(tenantId, NAMESPACE, "flow-concurrency-queue", null, null, Duration.ofSeconds(30));
        assertThat(execution1.getState().isRunning()).isTrue();

        Flow flow = flowRepository
            .findById(tenantId, NAMESPACE, "flow-concurrency-queue", Optional.empty())
            .orElseThrow();
        Execution execution2 = runnerUtils.emitAndAwaitExecution(e -> e.getState().isQueued(), Execution.newExecution(flow, null, null, Optional.empty()));
        assertThat(execution2.getState().getCurrent()).isEqualTo(State.Type.QUEUED);

        // manually update the concurrency count so that queued protection kicks in and no new execution would be popped
        ConcurrencyLimit concurrencyLimit = concurrencyLimitRepository.findById(tenantId, NAMESPACE, "flow-concurrency-queue").orElseThrow();
        concurrencyLimit = concurrencyLimit.withRunning(concurrencyLimit.getRunning() + 1);
        concurrencyLimitRepository.update(concurrencyLimit);

        Execution executionResult1 = runnerUtils.awaitExecution(e -> e.getState().getCurrent().equals(State.Type.SUCCESS), execution1);
        assertThat(executionResult1.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        // we wait for a few ms and checked that the second execution is still queued
        Thread.sleep(500);
        Execution executionResult2 = runnerUtils.awaitExecution(e -> e.getState().isQueued(), execution2);
        assertThat(executionResult2.getState().getCurrent()).isEqualTo(State.Type.QUEUED);

        // we manually reset the concurrency count to avoid messing with any other tests
        concurrencyLimitRepository.update(concurrencyLimit.withRunning(concurrencyLimit.getRunning() - 1));
    }

    public void flowConcurrencyLoop(String tenantId) throws QueueException, TimeoutException {
        // #19705: with a flow concurrency limit of 1, the LOOP child executions must not
        // compete for the parent flow's only slot — the parent already holds it while the
        // loop runs, so gating them deadlocks the execution.
        Execution execution = runnerUtils.runOne(tenantId, NAMESPACE, "flow-concurrency-loop");

        assertThat(execution.getState().getCurrent()).isEqualTo(Type.SUCCESS);

        List<Execution> subExecutions = executionRepository.findLoopSubExecutions(tenantId, execution.getId(), null);
        assertThat(subExecutions).hasSize(3);
        assertThat(subExecutions).allMatch(sub -> sub.getState().getCurrent() == State.Type.SUCCESS);
    }

    void flowConcurrencyScheduled(String tenantId) throws QueueException {
        Execution execution1 = runnerUtils.runOneUntilRunning(tenantId, NAMESPACE, "flow-concurrency-queue", null, null, Duration.ofSeconds(30));
        assertThat(execution1.getState().isRunning()).isTrue();

        Flow flow = flowRepository
            .findById(tenantId, NAMESPACE, "flow-concurrency-queue", Optional.empty())
            .orElseThrow();

        Execution scheduledExecution = Execution.newExecution(flow, null, null, Optional.empty())
            .withScheduleDate(java.time.Instant.now().plusSeconds(1));

        Execution execution2 = runnerUtils.emitAndAwaitExecution(
            e -> e.getState().getCurrent().equals(State.Type.QUEUED) || e.getState().getCurrent().equals(State.Type.RUNNING),
            scheduledExecution,
            Duration.ofSeconds(10)
        );

        assertThat(execution2.getState().getCurrent()).isEqualTo(State.Type.QUEUED);

        // cleanup
        runnerUtils.awaitExecution(e -> e.getState().getCurrent().equals(State.Type.SUCCESS), execution1);
        runnerUtils.awaitExecution(e -> e.getState().getCurrent().equals(State.Type.SUCCESS), execution2);
    }

}
