package io.kestra.executor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import io.kestra.core.exceptions.FlowNotFoundException;
import io.kestra.core.metrics.MetricRegistry;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionKind;
import io.kestra.core.models.executions.LoopExecutionEvent;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.runners.ExecutionDelay;
import io.kestra.core.runners.FlowMetaStoreInterface;
import io.kestra.core.services.ExecutionService;
import io.kestra.core.services.ExecutionService.ExecutionWithTaskRun;
import io.kestra.core.services.FlowService;
import io.kestra.plugin.core.flow.PausableTask;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * Processes matured {@link ExecutionDelay}s — paused flows to resume, failed tasks/flows to retry,
 * WaitFor tasks to continue — and returns the resulting {@link ExecutorContext}s to the caller.
 * <p>
 * IMPORTANT — transactional outbox: {@link #processExpired(Instant)} runs its callback inside the
 * delay state store's transaction ({@code processExpired} implementations wrap the whole iteration
 * in a single transaction on JDBC). Queue messages must never be emitted from inside that
 * transaction: on brokers with their own transactionality (e.g. Kafka), a consumer can observe the
 * message before the state-store transaction commits, find no execution row, and silently drop the
 * event. This class therefore deliberately has <b>no queue dependency</b> — it only collects and
 * returns the contexts, and the caller emits them <b>after</b> this method returns, i.e. after the
 * transaction has committed.
 */
@Singleton
@Slf4j
public class ExecutionDelayProcessor {
    private final ExecutionDelayStateStore executionDelayStateStore;
    private final ExecutionStateStore executionStateStore;
    private final FlowMetaStoreInterface flowMetaStore;
    private final FlowService flowService;
    private final ExecutionService executionService;
    private final ExecutorService executorService;
    private final MetricRegistry metricRegistry;
    private final DispatchQueueInterface<LoopExecutionEvent> loopExecutionEventQueue;

    @Inject
    public ExecutionDelayProcessor(
        ExecutionDelayStateStore executionDelayStateStore,
        ExecutionStateStore executionStateStore,
        FlowMetaStoreInterface flowMetaStore,
        FlowService flowService,
        ExecutionService executionService,
        ExecutorService executorService,
        MetricRegistry metricRegistry,
        DispatchQueueInterface<LoopExecutionEvent> loopExecutionEventQueue) {
        this.executionDelayStateStore = executionDelayStateStore;
        this.executionStateStore = executionStateStore;
        this.flowMetaStore = flowMetaStore;
        this.flowService = flowService;
        this.executionService = executionService;
        this.executorService = executorService;
        this.metricRegistry = metricRegistry;
        this.loopExecutionEventQueue = loopExecutionEventQueue;
    }

    /**
     * Processes every delay matured at {@code now} and returns the updated executor contexts.
     * The caller must emit the returned contexts only after this method returns — never from
     * inside the state-store transaction (see the class Javadoc).
     */
    public List<ExecutorContext> processExpired(Instant now) {
        List<ExecutorContext> executors = new ArrayList<>();

        executionDelayStateStore.processExpired(
            now, executionDelay -> process(executionDelay).ifPresent(executors::add)
        );

        return executors;
    }

    private Optional<ExecutorContext> process(ExecutionDelay executionDelay) {
        return executionStateStore.lock(executionDelay.getExecutionId(), execution ->
        {
            ExecutorContext executor = new ExecutorContext(execution);

            metricRegistry
                .counter(
                    MetricRegistry.METRIC_EXECUTOR_EXECUTION_DELAY_ENDED_COUNT, MetricRegistry.METRIC_EXECUTOR_EXECUTION_DELAY_ENDED_COUNT_DESCRIPTION,
                    metricRegistry.tags(executor.getExecution())
                )
                .increment();

            try {
                // Handle paused tasks and scheduledAt
                // Also skip if the execution is being killed (KILLING is not yet terminated but must not be resumed).
                if (
                    executionDelay.getDelayType().equals(ExecutionDelay.DelayType.RESUME_FLOW)
                        && !execution.getState().isTerminated()
                        && execution.getState().getCurrent() != State.Type.KILLING
                ) {
                    if (executionDelay.getTaskRunId() == null) {
                        // a scheduled start must not revive an execution that already left CREATED (force run, reschedule)
                        if (!execution.getState().isCreated()) {
                            log.warn("Skipping the expired scheduled start of the execution '{}': it is no longer CREATED.", execution.getId());
                            return null;
                        }

                        // if taskRunId is null, this means we restart a flow that was delayed at startup (scheduled on)
                        Execution markAsExecution = execution.withState(executionDelay.getState());
                        executor = executor.withExecution(markAsExecution, "pausedRestart");
                    } else {
                        // if there is a taskRun it means we restart a paused task
                        // The delay is only removed when it expires, so a Pause already resumed
                        // (manually via the API, or by a kill) still has a pending delay. Resuming it a
                        // second time would re-generate the Pause outputs without the onResume inputs and
                        // wipe them, so we skip the delay unless the task run is still paused.
                        // The task run is resolved the same way markAs() does below — it may live in a loop
                        // sub-execution — so the guard cannot drop a delay and leave its task run paused forever.
                        Optional<ExecutionWithTaskRun> pausedTaskRun = executionService.findExecutionWithTaskRun(execution, executionDelay.getTaskRunId());
                        if (pausedTaskRun.isEmpty() || pausedTaskRun.get().taskRun().getState().getCurrent() != State.Type.PAUSED) {
                            log.debug(
                                "Skipping the expired pause delay of the task run '{}' of the execution '{}': it is no longer paused.",
                                executionDelay.getTaskRunId(),
                                execution.getId()
                            );
                            return null;
                        }

                        FlowWithSource flow = flowMetaStore.findByExecutionForRuntime(execution).orElseThrow(() -> new FlowNotFoundException(execution));
                        Task task = flow.findTaskByTaskId(pausedTaskRun.get().taskRun().getTaskId());

                        Optional<PausableTask.Decision> expiredDecision = task instanceof PausableTask pausableTask ? pausableTask.expiredDecision() : Optional.empty();
                        Execution markAsExecution = expiredDecision.isPresent()
                            ? executionService.decide(
                                pausedTaskRun.get().execution(),
                                flow,
                                executionDelay.getTaskRunId(),
                                expiredDecision.get(),
                                null,
                                null,
                                false
                            )
                            : executionService.markAs(
                                execution,
                                flow,
                                executionDelay.getTaskRunId(),
                                executionDelay.getState()
                            );

                        if (markAsExecution.getKind() == ExecutionKind.LOOP) {
                            // notify the parent execution
                            loopExecutionEventQueue.emit(new LoopExecutionEvent(markAsExecution.getLoopRun(), markAsExecution.getId(), markAsExecution.getState().getCurrent(), null, null));
                        }

                        executor = executor.withExecution(markAsExecution, "pausedRestart");
                    }
                }
                // Handle failed task retries — skip if the execution is being killed so the retry does not race
                // the kill, or is already over (killed while it waited): a retry must never revive a terminated execution
                else if (
                    executionDelay.getDelayType().equals(ExecutionDelay.DelayType.RESTART_FAILED_TASK)
                        && execution.getState().getCurrent() != State.Type.KILLING
                        && !execution.getState().isTerminated()
                ) {
                    // a task run interrupted while it waited for its retry (e.g. by a LoopUntil reaching its maxDuration) must not run again
                    Optional<ExecutionWithTaskRun> retryingTaskRun = executionService.findExecutionWithTaskRun(execution, executionDelay.getTaskRunId());
                    if (retryingTaskRun.isEmpty() || !retryingTaskRun.get().taskRun().getState().isRetrying()) {
                        log.debug(
                            "Skipping the expired retry delay of the task run '{}' of the execution '{}': it is no longer retrying.",
                            executionDelay.getTaskRunId(),
                            execution.getId()
                        );
                        return null;
                    }

                    FlowWithSource flow = flowMetaStore.findByExecutionForRuntime(execution).orElseThrow(() -> new FlowNotFoundException(execution));
                    Execution newAttempt = executionService.retryTask(
                        execution,
                        flow,
                        executionDelay.getTaskRunId()
                    );
                    executor = executor.withExecution(newAttempt, "retryFailedTask");
                }
                // Handle failed flow retries — skip if the execution is being killed so the retry does not race the kill
                else if (
                    executionDelay.getDelayType().equals(ExecutionDelay.DelayType.RESTART_FAILED_FLOW)
                        && execution.getState().getCurrent() != State.Type.KILLING
                ) {
                    FlowWithSource flow = flowMetaStore.findByExecutionForRuntime(execution).orElseThrow(() -> new FlowNotFoundException(execution));
                    if (
                        !flowService.isLive(execution.getTenantId(), execution.getNamespace(), execution.getFlowId())
                            || flowService.isDisabled(execution.getTenantId(), execution.getNamespace(), execution.getFlowId(), Optional.empty())
                    ) {
                        // the execution was marked RETRIED in anticipation of its replacement, so anything else means it was changed since
                        return State.Type.RETRIED == execution.getState().getCurrent() ? executorService.failRetriedExecution(executor, flow) : null;
                    }

                    Execution newExecution = executionService.replay(executor.getExecution(), flow, null, null, Optional.empty());
                    executor = executor.withExecution(newExecution, "retryFailedFlow");
                }
                // Handle WaitFor: skip if the execution is over (killed while it waited), it must never be revived, or if a restart dropped the task run
                else if (
                    executionDelay.getDelayType().equals(ExecutionDelay.DelayType.CONTINUE_FLOWABLE)
                        && !execution.getState().isTerminated()
                        && execution.findTaskRunByTaskRunIdIfPresent(executionDelay.getTaskRunId()).isPresent()
                ) {
                    Execution newExecution = executionService.retryWaitFor(executor.getExecution(), executionDelay.getTaskRunId());
                    executor = executor.withExecution(newExecution, "continueLoop");
                }
                // Handle a LoopUntil that reached its maxDuration with a child still running — skip if the execution is being killed or is over
                else if (
                    executionDelay.getDelayType().equals(ExecutionDelay.DelayType.LOOP_UNTIL_MAX_DURATION)
                        && execution.getState().getCurrent() != State.Type.KILLING
                        && !execution.getState().isTerminated()
                ) {
                    FlowWithSource flow = flowMetaStore.findByExecutionForRuntime(execution).orElseThrow(() -> new FlowNotFoundException(execution));
                    executor = executorService.handleLoopUntilMaxDuration(executor.withFlow(flow), executionDelay.getTaskRunId());
                }
                // Handle flowable retries (RETRY_FLOWABLE): wipe the flowable's children and run it again
                // Skip if the execution is being killed so the retry does not race the kill
                else if (
                    executionDelay.getDelayType().equals(ExecutionDelay.DelayType.RESTART_FLOWABLE)
                        && execution.getState().getCurrent() != State.Type.KILLING
                ) {
                    Execution newAttempt = executionService.retryFlowable(
                        executor.getExecution(),
                        executionDelay.getTaskRunId()
                    );
                    executor = executor.withExecution(newAttempt, "retryFlowable");
                }
            } catch (Exception e) {
                executor = executorService.handleFailedExecutionFromExecutor(executor, e);
            }

            return executor;
        });
    }
}
