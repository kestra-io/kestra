package io.kestra.executor.handler;

import java.io.IOException;
import java.time.Instant;
import java.util.*;

import org.apache.commons.lang3.tuple.Pair;

import io.kestra.core.exceptions.FlowNotFoundException;
import io.kestra.core.exceptions.InternalException;
import io.kestra.core.killswitch.EvaluationType;
import io.kestra.core.killswitch.KillSwitchService;
import io.kestra.core.models.executions.*;
import io.kestra.core.models.executions.statistics.TaskRunStatistic;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.tasks.retrys.AbstractRetry;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.runners.*;
import io.kestra.core.services.ExecutionService;
import io.kestra.core.services.TaskOutputService;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.MapUtils;
import io.kestra.core.utils.TruthUtils;
import io.kestra.executor.*;
import io.kestra.plugin.core.flow.Loop;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * Handles {@link LoopExecutionEvent} messages, propagating loop sub-execution state changes
 * (terminated or paused) to the parent execution.
 */
@Singleton
@Slf4j
public class LoopExecutionEventMessageHandler implements ExecutorMessageHandler<LoopExecutionEvent> {
    private final ExecutorService executorService;
    private final ExecutionService executionService;
    private final TaskOutputService taskOutputService;
    private final ExecutionStateStore executionStateStore;
    private final RunContextFactory runContextFactory;
    private final FlowMetaStoreInterface flowMetaStore;
    private final DispatchQueueInterface<Execution> executionQueue;
    private final BroadcastQueueInterface<FollowExecutionEvent> followExecutionEventQueue;
    private final KillSwitchService killSwitchService;
    private final RunContextLoggerFactory runContextLoggerFactory;
    private final ExecutionDelayStateStore executionDelayStateStore;

    @Inject
    public LoopExecutionEventMessageHandler(
        ExecutorService executorService,
        ExecutionService executionService,
        TaskOutputService taskOutputService,
        ExecutionStateStore executionStateStore,
        RunContextFactory runContextFactory,
        FlowMetaStoreInterface flowMetaStore,
        DispatchQueueInterface<Execution> executionQueue,
        BroadcastQueueInterface<FollowExecutionEvent> followExecutionEventQueue,
        KillSwitchService killSwitchService,
        RunContextLoggerFactory runContextLoggerFactory,
        ExecutionDelayStateStore executionDelayStateStore) {
        this.executorService = executorService;
        this.executionService = executionService;
        this.taskOutputService = taskOutputService;
        this.executionStateStore = executionStateStore;
        this.runContextFactory = runContextFactory;
        this.flowMetaStore = flowMetaStore;
        this.executionQueue = executionQueue;
        this.followExecutionEventQueue = followExecutionEventQueue;
        this.killSwitchService = killSwitchService;
        this.runContextLoggerFactory = runContextLoggerFactory;
        this.executionDelayStateStore = executionDelayStateStore;
    }

    @Override
    public Optional<ExecutorContext> handle(LoopExecutionEvent message) {
        if (killSwitchService.evaluate(message.executionId()) != EvaluationType.PASS) {
            log.warn("Ignoring loop execution event for sub-execution {} as there is a kill switch on it", message.executionId());
            return Optional.empty();
        }
        if (killSwitchService.evaluate(message.loopRun().parent().getId()) != EvaluationType.PASS) {
            log.warn("Ignoring loop execution event for parent execution {} as there is a kill switch on it", message.loopRun().parent().getId());
            return Optional.empty();
        }

        if (log.isDebugEnabled()) {
            executorService.log(log, true, message);
        }

        if (message.state().isPaused()) {
            return handlePaused(message);
        }
        if (message.state().isBreakpoint()) {
            return handleBreakpoint(message);
        }
        if (message.state() == State.Type.RESTARTED) {
            return handleRestarted(message);
        }
        return handleTerminated(message);
    }

    private Optional<ExecutorContext> handleTerminated(LoopExecutionEvent message) {
        return executionStateStore.lock(message.loopRun().parent().getId(), execution ->
        {
            try {
                final FlowWithSource flow = flowMetaStore.findByExecutionForRuntime(execution).orElseThrow(() -> new FlowNotFoundException(execution));
                // the Loop task run was removed by a WorkingDirectory that runs again, which killed its iterations
                if (execution.findTaskRunByTaskRunIdIfPresent(message.loopRun().taskRunId()).isEmpty()) {
                    log.warn("Ignoring loop execution event for sub-execution {} as its Loop task run no longer exists", message.executionId());
                    return null;
                }
                ExecutorContext executor = new ExecutorContext(execution, flow);
                TaskRun parentTaskRun = execution.findTaskRunByTaskRunId(message.loopRun().taskRunId());

                // nothing is in flight while the Loop is RETRYING: ignore the event before it changes any counter
                if (parentTaskRun.getState().isRetrying()) {
                    log.debug("Ignoring a stale event of loop iteration {}", message.executionId());
                    return null;
                }

                Loop loop = (Loop) executor.getFlow().findTaskByTaskId(message.loopRun().taskId());

                // record this iteration's terminal state before deciding whether to keep looping
                Map<String, Object> outputs = taskOutputService.getOutputs(parentTaskRun);
                if (message.state() == State.Type.FAILED
                    && loop.getRetry() != null
                    && loop.getRetry().getBehavior() == AbstractRetry.Behavior.RETRY_FLOWABLE) {
                    Execution iteration = executionStateStore.findByIdWithoutAcl(message.executionId());
                    if (iteration != null) {
                        int failures = (int) iteration.getState().getHistories().stream()
                            .filter(history -> history.getState() == State.Type.FAILED)
                            .count();
                        @SuppressWarnings("unchecked")
                        Map<String, Integer> handled = new HashMap<>(
                            (Map<String, Integer>) outputs.getOrDefault(Loop.HANDLED_FAILURES_OUTPUT, Map.of())
                        );

                        if (iteration.getState().getCurrent() != State.Type.FAILED
                            || failures <= handled.getOrDefault(message.executionId(), 0)) {
                            log.debug("Ignoring a stale FAILED event of loop iteration {}", message.executionId());
                            return null;
                        }

                        handled.put(message.executionId(), failures);
                        outputs.put(Loop.HANDLED_FAILURES_OUTPUT, handled);
                    }
                }

                int iterationCount = (Integer) outputs.get(Loop.ITERATION_COUNT_OUTPUT);
                int runningIteration = (Integer) outputs.get(Loop.RUNNING_ITERATIONS_OUTPUT) - 1;
                @SuppressWarnings("unchecked")
                Map<String, Integer> terminatedByState = outputs.containsKey(Loop.TERMINATED_ITERATIONS_OUTPUT)
                    ? (Map<String, Integer>) outputs.get(Loop.TERMINATED_ITERATIONS_OUTPUT)
                    : HashMap.newHashMap(6);
                terminatedByState.merge(message.state().name(), 1, Integer::sum);
                int terminatedIteration = terminatedByState.values().stream().mapToInt(Integer::intValue).sum();
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> taskOutputs = outputs.containsKey(Loop.OUTPUTS_OUTPUT)
                    ? (List<Map<String, Object>>) outputs.get(Loop.OUTPUTS_OUTPUT)
                    : new ArrayList<>();
                if (!MapUtils.isEmpty(message.outputs())) {
                    taskOutputs.add(buildIterationOutput(message));
                }
                // running total of task runs from completed iterations, folded into the parent
                // execution's statistics accumulator once the loop terminates (terminateLoop)
                @SuppressWarnings("unchecked")
                TaskRunStatistic previousStatistic = TaskRunStatistic.fromMap((Map<String, Object>) outputs.get(Loop.TASK_RUN_STATISTIC_OUTPUT));
                // a failure that will be retried is only recorded: the retry is scheduled once no iteration is running or paused
                boolean willBeRetried = failedAttemptWillBeRetried(parentTaskRun, loop, message.state());
                TaskRunStatistic taskRunStatistic = willBeRetried ? previousStatistic : previousStatistic.plus(message.taskRunStatistic());

                @SuppressWarnings("unchecked")
                List<String> retryIterations = new ArrayList<>((List<String>) outputs.getOrDefault(Loop.RETRY_ITERATIONS_OUTPUT, List.of()));
                if (willBeRetried) {
                    retryIterations.add(message.executionId());
                    outputs.put(Loop.RETRY_ITERATIONS_OUTPUT, retryIterations);
                }
                State.Type completedState = retryIterations.isEmpty() ? State.Type.SUCCESS : State.Type.FAILED;

                // nothing is in flight while the Loop is RETRYING, so an event received then is a stale one
                boolean loopAlreadyEnded = parentTaskRun.getState().isTerminated()
                    || execution.getState().getCurrent() == State.Type.KILLING;
                if (loopAlreadyEnded) {
                    computeOutputs(parentTaskRun, loop, outputs, taskOutputs, iterationCount, runningIteration, terminatedByState, null, taskRunStatistic);
                    if (loop.getTransmitFailed() && message.state().isTerminatedInError()) {
                        logLoopIterationFailure(parentTaskRun, loop, executor, message);
                    }
                    followExecutionEventQueue.emit(new FollowExecutionEvent(execution, ExecutionEventType.UPDATED));
                    return null;
                }

                if (willBeRetried) {
                    logLoopIterationFailure(parentTaskRun, loop, executor, message);
                }

                if (loop.getTransmitFailed() && message.state().isTerminatedInError() && !willBeRetried) {
                    // the failure happened inside an isolated loop sub-execution: log inside the parent exec
                    computeOutputs(parentTaskRun, loop, outputs, taskOutputs, iterationCount, runningIteration, terminatedByState, null, taskRunStatistic);
                    logLoopIterationFailure(parentTaskRun, loop, executor, message);
                    // immediately terminate the loop
                    return terminateLoop(parentTaskRun, loop, executor, message.state(), taskRunStatistic);
                } else {
                    // Check the next iteration index
                    int nextIndex = runningIteration + terminatedIteration;
                    if (nextIndex < iterationCount) {
                        RunContext runContext = runContextFactory.of(executor.getFlow(), loop, executor.getExecution(), parentTaskRun);

                        // decide if we should continue to iterate or not
                        if (loop.getBreakWhen() != null && !willBeRetried) {
                            Map<String, Object> iterationVariables = Map.of(
                                "item", RunVariables.of(message.loopRun(), runContext.logger()),
                                "iteration", Map.of(
                                    "executionId", message.executionId(),
                                    "state", message.state(),
                                    "outputs", MapUtils.emptyOnNull(message.outputs())
                                )
                            );
                            boolean shouldBreak = runContext.render(loop.getBreakWhen()).as(String.class, iterationVariables).map(s -> TruthUtils.isTruthy(s)).orElse(false);
                            if (shouldBreak) {
                                // update the outputs with SKIPPED iterations
                                terminatedByState.put(State.Type.SKIPPED.name(), iterationCount - nextIndex);
                                computeOutputs(parentTaskRun, loop, outputs, taskOutputs, iterationCount, runningIteration, terminatedByState, null, taskRunStatistic);

                                if (runningIteration > 0) {
                                    followExecutionEventQueue.emit(new FollowExecutionEvent(execution, ExecutionEventType.UPDATED));
                                    return null;
                                }
                                return terminateLoop(parentTaskRun, loop, executor, completedState, taskRunStatistic);
                            }
                        }

                        if (outputs.containsKey(Loop.NEXT_OFFSET_OUTPUT)) {
                            // URI mode: seek to stored offset and read the next value
                            long nextOffset = ((Number) outputs.get(Loop.NEXT_OFFSET_OUTPUT)).longValue();
                            String valuesUri = FlowableUtils.resolveLoopValuesUri(runContext, loop.getValues())
                                .orElseThrow(() -> new InternalException("Loop has a nextOffset output but values did not resolve to a URI"));
                            var valuesAndOffset = FlowableUtils.readLoopValuesFromUri(runContext, valuesUri, nextOffset, 1);
                            if (valuesAndOffset.getLeft().isEmpty()) {
                                throw new InternalException(
                                    "Loop 'values' has no value left at offset %d for iteration %d; the underlying source likely changed between iterations.".formatted(nextOffset, nextIndex)
                                );
                            }
                            String value = valuesAndOffset.getLeft().getFirst();
                            computeOutputs(parentTaskRun, loop, outputs, taskOutputs, iterationCount, runningIteration + 1, terminatedByState, valuesAndOffset.getRight(), taskRunStatistic);
                            var loopExecution = executor.getExecution().loopExecution(parentTaskRun, nextIndex, null, value, loop.getParseValues(), true);
                            executionQueue.emit(loopExecution);
                        } else {
                            // Non-URI mode: resolve all values in memory and pick by index
                            computeOutputs(parentTaskRun, loop, outputs, taskOutputs, iterationCount, runningIteration + 1, terminatedByState, null, taskRunStatistic);
                            var either = FlowableUtils.resolveValues(runContext, loop.getValues());
                            if (either.isLeft()) {
                                List<String> values = either.getLeft();
                                if (nextIndex >= values.size()) {
                                    throw new InternalException(
                                        "Loop 'values' resolved to %d element(s), but iteration %d was expected; the underlying source likely changed between iterations."
                                            .formatted(values.size(), nextIndex)
                                    );
                                }
                                String value = values.get(nextIndex);
                                var loopExecution = executor.getExecution().loopExecution(parentTaskRun, nextIndex, null, value, loop.getParseValues(), false);
                                executionQueue.emit(loopExecution);
                            } else {
                                List<Pair<String, String>> values = either.getRight();
                                if (nextIndex >= values.size()) {
                                    throw new InternalException(
                                        "Loop 'values' resolved to %d element(s), but iteration %d was expected; the underlying source likely changed between iterations."
                                            .formatted(values.size(), nextIndex)
                                    );
                                }
                                Pair<String, String> value = values.get(nextIndex);
                                var loopExecution = executor.getExecution().loopExecution(parentTaskRun, nextIndex, value.getKey(), value.getValue(), loop.getParseValues(), false);
                                executionQueue.emit(loopExecution);
                            }
                        }

                        // we don't update the execution itself as the loop is still running, but we send a follow execution event to update the UI
                        followExecutionEventQueue.emit(new FollowExecutionEvent(execution, ExecutionEventType.UPDATED));
                        return null;
                    } else {
                        // All iterations have been started — save the decremented counts and either
                        // terminate (if all are done) or wait for the remaining in-flight ones.
                        computeOutputs(parentTaskRun, loop, outputs, taskOutputs, iterationCount, runningIteration, terminatedByState, null, taskRunStatistic);

                        if (terminatedIteration == iterationCount) {
                            // All iterations have completed — end the loop with success.
                            return terminateLoop(parentTaskRun, loop, executor, completedState, taskRunStatistic);
                        } else {
                            // Some iterations are still running — wait for them.
                            // we don't update the execution itself as the loop is still running, but we send a follow execution event to update the UI
                            followExecutionEventQueue.emit(new FollowExecutionEvent(execution, ExecutionEventType.UPDATED));
                            return null;
                        }
                    }
                }
            } catch (FlowNotFoundException e) {
                // avoid infinite loop for FlowNotFoundException
                if (!execution.getState().getCurrent().isFailed()) {
                    return executorService.handleFailedExecutionFromExecutor(new ExecutorContext(execution), e);
                }

                return null;
            } catch (InternalException | QueueException | IOException e) {
                return executorService.handleFailedExecutionFromExecutor(new ExecutorContext(execution), e);
            }
        });
    }

    private Optional<ExecutorContext> handlePaused(LoopExecutionEvent message) {
        return executionStateStore.lock(message.loopRun().parent().getId(), execution ->
        {
            try {
                ExecutorContext executor = new ExecutorContext(execution);
                // throws InternalException if not found — treated as a hard failure below
                TaskRun loopTaskRun = execution.findTaskRunByTaskRunId(message.loopRun().taskRunId());

                Execution pausedExecution = executionService.pauseFlowable(execution, loopTaskRun);

                return executor.withExecution(pausedExecution, "pausedLoopIteration");
            } catch (InternalException e) {
                return executorService.handleFailedExecutionFromExecutor(new ExecutorContext(execution), e);
            }
        });
    }

    private Optional<ExecutorContext> handleBreakpoint(LoopExecutionEvent message) {
        return executionStateStore.lock(message.loopRun().parent().getId(), execution ->
        {
            if (!execution.getState().getCurrent().onlyRunning()) {
                return null;
            }

            try {
                Execution suspended = executionService.suspendAtLoopBreakpoint(execution);
                return new ExecutorContext(execution).withExecution(suspended, "loopIterationBreakpoint");
            } catch (QueueException e) {
                return executorService.handleFailedExecutionFromExecutor(new ExecutorContext(execution), e);
            }
        });
    }

    private Optional<ExecutorContext> handleRestarted(LoopExecutionEvent message) {
        return executionStateStore.lock(message.loopRun().parent().getId(), execution ->
        {
            // handleRestarted should only come from a paused loop iteration that has been restarted
            if (!execution.getState().isPaused()) {
                return executorService.handleFailedExecutionFromExecutor(new ExecutorContext(execution), new IllegalArgumentException("The execution should be paused."));
            }

            try {
                ExecutorContext executor = new ExecutorContext(execution);
                // throws InternalException if not found — treated as a hard failure below
                TaskRun loopTaskRun = execution.findTaskRunByTaskRunId(message.loopRun().taskRunId());

                Execution resumedExecution = executionService.resumeFlowable(execution, loopTaskRun, message.executionId());

                return executor.withExecution(resumedExecution, "resumedLoopIteration");
            } catch (InternalException e) {
                return executorService.handleFailedExecutionFromExecutor(new ExecutorContext(execution), e);
            }
        });
    }

    private void logLoopIterationFailure(TaskRun parentTaskRun, Loop loop, ExecutorContext executor, LoopExecutionEvent message) {
        RunContextLogger runContextLogger = runContextLoggerFactory.create(parentTaskRun, loop, executor.getExecution().getKind());
        runContextLogger.logger().error(
            "Loop iteration {} ended in {} in sub-execution [[link execution=\"{}\" flowId=\"{}\" namespace=\"{}\"]], check that execution's logs for details",
            message.loopRun().index(),
            message.state(),
            message.executionId(),
            executor.getExecution().getFlowId(),
            executor.getExecution().getNamespace()
        );
    }

    private Map<String, Object> buildIterationOutput(LoopExecutionEvent message) {
        Map<String, Object> item = HashMap.newHashMap(3);
        item.put("value", message.loopRun().value());
        item.put("iteration", message.loopRun().index());
        if (message.loopRun().key() != null) {
            item.put("key", message.loopRun().key());
        }
        return Map.of(
            "item", item,
            "outputs", message.outputs()
        );
    }

    private void computeOutputs(TaskRun parentTaskRun, Loop loop, Map<String, Object> outputs, List<Map<String, Object>> taskOutputs, Integer iterationCount, Integer runningIteration,
        Map<String, Integer> terminatedByState,
        Long offset, TaskRunStatistic taskRunStatistic)
        throws InternalException {
        outputs.put(Loop.ITERATION_COUNT_OUTPUT, iterationCount);
        outputs.put(Loop.RUNNING_ITERATIONS_OUTPUT, runningIteration);
        outputs.put(Loop.TERMINATED_ITERATIONS_OUTPUT, terminatedByState);
        if (offset != null) {
            outputs.put(Loop.NEXT_OFFSET_OUTPUT, offset);
        }
        if (!taskOutputs.isEmpty() || !ListUtils.isEmpty(loop.getOutputs())) {
            outputs.put(Loop.OUTPUTS_OUTPUT, taskOutputs);
        }
        if (taskRunStatistic.count() > 0) {
            outputs.put(Loop.TASK_RUN_STATISTIC_OUTPUT, taskRunStatistic.toMap());
        }
        taskOutputService.saveOutputs(parentTaskRun, outputs);
    }

    // terminate the loop and its attempts
    private ExecutorContext terminateLoop(TaskRun parentTaskRun, Task task, final ExecutorContext executor, State.Type state, TaskRunStatistic taskRunStatistic) throws InternalException {
        // RETRY_FLOWABLE: a failed iteration schedules a retry of the failing iteration instead of failing the loop
        if (
            state == State.Type.FAILED
                && task.getRetry() != null
                && task.getRetry().getBehavior() == AbstractRetry.Behavior.RETRY_FLOWABLE
        ) {
            TaskRun failedTaskRun = parentTaskRun.withStateAndAttempt(State.Type.FAILED);
            Instant nextRetryDate = failedTaskRun.nextRetryDate(task.getRetry());
            // null once maxAttempts / maxDuration is reached, the loop then fails normally below
            if (nextRetryDate != null) {
                executor.withExecution(
                    executor.getExecution()
                        .withTaskRun(failedTaskRun.withState(State.Type.RETRYING))
                        .withState(State.Type.RETRYING),
                    "retryLoop"
                );

                // saved here, inside the execution lock: nothing else persists the delays of a loop event
                executionDelayStateStore.save(
                    ExecutionDelay.builder()
                        .taskRunId(parentTaskRun.getId())
                        .executionId(executor.getExecution().getId())
                        .date(nextRetryDate)
                        .state(State.Type.RUNNING)
                        .delayType(ExecutionDelay.DelayType.RESTART_FLOWABLE)
                        .build()
                );

                return executor;
            }
        }

        State.Type finalState = switch (state) {
            case FAILED -> stateFailure(task);
            case KILLED, CANCELLED -> state;
            default -> State.Type.SUCCESS;
        };
        // as loops can run concurrently, the state might already be set by another task run
        TaskRun newTaskRun = parentTaskRun.getState().getCurrent() == finalState ? parentTaskRun : parentTaskRun.withStateAndAttempt(finalState);

        // fold the loop's accumulated task-run statistic into the parent execution's own accumulator
        if (taskRunStatistic.count() > 0) {
            Execution execution = executor.getExecution();
            executor.withExecution(
                execution.withMetadata(execution.getMetadata().withTaskRunStatisticPlus(taskRunStatistic)),
                "loopTaskRunStatistic"
            );
        }

        WorkerTaskResult workerTaskResult = new WorkerTaskResult(newTaskRun);
        executorService.addWorkerTaskResult(executor, () -> executor.getFlow(), workerTaskResult);
        return executor;
    }

    private State.Type stateFailure(Task task) {
        return task.isAllowFailure() ? (task.isAllowWarning() ? State.Type.SUCCESS : State.Type.WARNING) : State.Type.FAILED;
    }

    private boolean failedAttemptWillBeRetried(TaskRun parentTaskRun, Loop loop, State.Type state) {
        if (state != State.Type.FAILED || loop.getRetry() == null
            || loop.getRetry().getBehavior() != AbstractRetry.Behavior.RETRY_FLOWABLE) {
            return false;
        }
        return loop.getTransmitFailed()
            && parentTaskRun.withStateAndAttempt(State.Type.FAILED).nextRetryDate(loop.getRetry()) != null;
    }
}
