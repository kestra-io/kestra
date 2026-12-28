package io.kestra.executor;

import java.io.IOException;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.lang3.tuple.Pair;
import org.slf4j.Logger;
import org.slf4j.event.Level;

import io.kestra.core.debug.Breakpoint;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.exceptions.InternalException;
import io.kestra.core.exceptions.NoMatchingWorkerQueueException;
import io.kestra.core.metrics.MetricRegistry;
import io.kestra.core.models.Label;
import io.kestra.core.models.executions.*;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.FlowInterface;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.flows.sla.Violation;
import io.kestra.core.models.tasks.*;
import io.kestra.core.models.tasks.Output;
import io.kestra.core.models.tasks.retrys.AbstractRetry;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.runners.*;
import io.kestra.core.runners.SubflowExecutionEnd;
import io.kestra.core.services.*;
import io.kestra.core.test.flow.TaskFixture;
import io.kestra.core.trace.propagation.RunContextTextMapSetter;
import io.kestra.core.utils.*;
import io.kestra.core.worker.WorkerQueues;
import io.kestra.plugin.core.flow.*;

import io.micronaut.core.annotation.Nullable;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.context.propagation.TextMapPropagator;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;

import static io.kestra.core.utils.Rethrow.throwFunction;

@Singleton
@Slf4j
public class ExecutorService {
    private final RunContextFactory runContextFactory;
    private final MetricRegistry metricRegistry;
    protected final FlowMetaStoreInterface flowExecutorInterface;
    private final ExecutionService executionService;
    private final WorkerQueueService workerQueueService;
    private final SLAService slaService;
    private final Optional<OpenTelemetry> openTelemetry;
    protected final BroadcastQueueInterface<ExecutionKilled> killQueue;
    private final DispatchQueueInterface<LoopExecutionEvent> loopExecutionEventQueue;
    private final RunContextLoggerFactory runContextLoggerFactory;
    private final RunContextInitializer runContextInitializer;
    private final TaskOutputService taskOutputService;
    private final ExecutionOutputService executionOutputService;
    private final PausedTaskNotifier pausedTaskNotifier;
    private final ExecutionStateStore executionStateStore;

    @Inject
    public ExecutorService(
        RunContextFactory runContextFactory,
        MetricRegistry metricRegistry,
        FlowMetaStoreInterface flowExecutorInterface,
        ExecutionService executionService,
        WorkerQueueService workerQueueService,
        SLAService slaService,
        Optional<OpenTelemetry> openTelemetry,
        BroadcastQueueInterface<ExecutionKilled> killQueue,
        DispatchQueueInterface<LoopExecutionEvent> loopExecutionEventQueue,
        RunContextLoggerFactory runContextLoggerFactory,
        RunContextInitializer runContextInitializer,
        TaskOutputService taskOutputService,
        ExecutionOutputService executionOutputService,
        PausedTaskNotifier pausedTaskNotifier,
        ExecutionStateStore executionStateStore) {
        this.runContextFactory = runContextFactory;
        this.metricRegistry = metricRegistry;
        this.flowExecutorInterface = flowExecutorInterface;
        this.executionService = executionService;
        this.workerQueueService = workerQueueService;
        this.slaService = slaService;
        this.openTelemetry = openTelemetry;
        this.killQueue = killQueue;
        this.loopExecutionEventQueue = loopExecutionEventQueue;
        this.runContextLoggerFactory = runContextLoggerFactory;
        this.runContextInitializer = runContextInitializer;
        this.taskOutputService = taskOutputService;
        this.executionOutputService = executionOutputService;
        this.pausedTaskNotifier = pausedTaskNotifier;
        this.executionStateStore = executionStateStore;
    }

    public ExecutionRunning processExecutionRunning(List<ScopedConcurrencyLimit> limits, List<Integer> runningCounts, int queuedCount, ExecutionRunning executionRunning) {
        for (int i = 0; i < limits.size(); i++) {
            ScopedConcurrencyLimit limit = limits.get(i);
            int runningCount = runningCounts.get(i);
            if (runningCount < limit.concurrency().getLimit()) {
                continue;
            }

            return switch (limit.concurrency().getBehavior()) {
                case QUEUE -> {
                    if (limit.scope() == ScopedConcurrencyLimit.Scope.FLOW && limit.concurrency().getQueueLimit() != null && queuedCount >= limit.concurrency().getQueueLimit()) {
                        Logs.logExecution(
                            executionRunning.getExecution(),
                            Level.INFO,
                            "Execution cancelled: concurrency queue limit reached ({}/{})", queuedCount, limit.concurrency().getQueueLimit()
                        );
                        runContextLoggerFactory.create(executionRunning.getExecution()).get().warn(
                            "Execution is CANCELLED due to concurrency queue limit reached ({}/{}).", queuedCount, limit.concurrency().getQueueLimit()
                        );

                        yield executionRunning
                            .withExecution(
                                executionRunning
                                    .getExecution()
                                    .withState(io.kestra.core.models.flows.State.Type.CANCELLED)
                            )
                            .withConcurrencyState(ExecutionRunning.ConcurrencyState.CANCELLED);
                    }

                    Logs.logExecution(
                        executionRunning.getExecution(),
                        Level.INFO,
                        "Execution is queued due to " + scopeDescription(limit) + "concurrency limit exceeded, {} running(s)",
                        runningCount
                    );
                    var newExecution = executionRunning.getExecution().withState(State.Type.QUEUED);
                    metricRegistry
                        .counter(MetricRegistry.METRIC_EXECUTOR_EXECUTION_QUEUED_COUNT, MetricRegistry.METRIC_EXECUTOR_EXECUTION_QUEUED_COUNT_DESCRIPTION, metricRegistry.tags(newExecution))
                        .increment();
                    yield executionRunning
                        .withExecution(newExecution)
                        .withConcurrencyState(ExecutionRunning.ConcurrencyState.QUEUED);
                }
                case CANCEL -> {
                    runContextLoggerFactory.create(executionRunning.getExecution()).get().warn(
                        "Execution is CANCELLED due to {}concurrency limit exceeded.", scopeDescription(limit)
                    );
                    yield executionRunning
                        .withExecution(executionRunning.getExecution().withState(State.Type.CANCELLED))
                        .withConcurrencyState(ExecutionRunning.ConcurrencyState.CANCELLED);
                }
                case FAIL -> {
                    var failedExecution = executionRunning.getExecution()
                        .failedExecutionFromExecutor(new IllegalStateException("Execution is FAILED due to " + scopeDescription(limit) + "concurrency limit exceeded"));
                    var logger = runContextLoggerFactory.create(executionRunning.getExecution());
                    logger.emitLogs(failedExecution.logs());
                    yield executionRunning
                        .withExecution(failedExecution.execution())
                        .withConcurrencyState(ExecutionRunning.ConcurrencyState.FAILED);
                }

            };
        }

        // if under every limit, run it!
        return runExecutionRunning(executionRunning);
    }

    private static ExecutionRunning runExecutionRunning(ExecutionRunning executionRunning) {
        return executionRunning
            .withExecution(executionRunning.getExecution().withState(State.Type.RUNNING))
            .withConcurrencyState(ExecutionRunning.ConcurrencyState.RUNNING);
    }

    private static String scopeDescription(ScopedConcurrencyLimit limit) {
        return switch (limit.scope()) {
            case FLOW -> "";
            case NAMESPACE -> "namespace '" + limit.namespace() + "' ";
            case TENANT -> "tenant ";
        };
    }

    public ExecutorContext process(ExecutorContext executor) {
        // previous failed (flow join can fail), just forward
        // or concurrency limit failed/cancelled the execution
        if (!executor.canBeProcessed() || executionService.isTerminated(executor.getFlow(), executor.getExecution())) {
            return executor;
        }

        long nanos = System.nanoTime();
        try {
            executor = this.handleRestart(executor);
            executor = this.handleEnd(executor);
            // if killing: kill the task runs no worker will ever answer for — created (not yet started)
            // and retrying (waiting on the executor's own retry delay, which a kill must not fire)
            executor = this.handleNeverRunnedKilling(executor);
            //then set the execution to killed
            executor = this.handleKilling(executor);

            // process next task if not killing, killed, queued or already terminated (an SLA may end it while afterExecution tasks are pending)
            if (
                executor.getExecution().getState().getCurrent() != State.Type.KILLING && executor.getExecution().getState().getCurrent() != State.Type.KILLED
                    && executor.getExecution().getState().getCurrent() != State.Type.QUEUED && !executor.getExecution().getState().isTerminated()
            ) {
                executor = this.handleNext(executor);
            }

            // but keep listeners on killing
            executor = this.handleAfterExecution(executor);

            // process flowable tasks
            executor = this.handleFlowableTasks(executor);

            // send worker task to the Worker
            // this is important to do it after handleFlowableTasks so tasks created by flowable tasks are processed immediately.
            executor = this.handleWorkerTasks(executor);

            // search for execution-updating tasks
            executor = this.handleExecutionUpdatingTasks(executor);

            // search for flow task
            executor = this.handleExecutableTasks(executor);
        } catch (Exception e) {
            return executor.withException(e, "process");
        } finally {
            metricRegistry
                .timer(
                    MetricRegistry.METRIC_EXECUTOR_EXECUTION_MESSAGE_PROCESS_DURATION, MetricRegistry.METRIC_EXECUTOR_EXECUTION_MESSAGE_PROCESS_DURATION_DESCRIPTION,
                    metricRegistry.tags(executor.getExecution())
                )
                .record(Duration.ofNanos(System.nanoTime() - nanos));
        }

        return executor;
    }

    public Execution onNext(Execution execution, int nextCount) {
        if (log.isTraceEnabled()) {
            Logs.logExecution(
                execution,
                Level.TRACE,
                "Found {} next(s) tasks to process",
                nextCount
            );
        }

        if (execution.getState().getCurrent() != State.Type.CREATED) {
            return execution;
        }

        metricRegistry
            .counter(MetricRegistry.METRIC_EXECUTOR_EXECUTION_STARTED_COUNT, MetricRegistry.METRIC_EXECUTOR_EXECUTION_STARTED_COUNT_DESCRIPTION, metricRegistry.tags(execution))
            .increment();

        Logs.logExecution(
            execution,
            Level.INFO,
            "Flow started"
        );

        return execution.withState(State.Type.RUNNING);
    }

    public ExecutorContext handleFailedExecutionFromExecutor(ExecutorContext executor, Exception e) {
        Execution.FailedExecutionWithLog failedExecutionWithLog = executor.getExecution().failedExecutionFromExecutor(e);
        var logger = runContextLoggerFactory.create(failedExecutionWithLog.execution());
        logger.emitLogs(failedExecutionWithLog.logs());
        return executor.withExecution(failedExecutionWithLog.execution(), "exception");
    }

    /**
     * Fails a RETRIED execution that no other execution will replace because its flow was deleted or disabled, so that it reports to its parent.
     * Only its afterExecution tasks are left running: a late result of any other task would make it report twice.
     */
    public ExecutorContext failRetriedExecution(ExecutorContext executor, FlowWithSource flow) {
        Execution execution = executor.getExecution();
        runContextLoggerFactory.create(execution).logger().error("The execution is not retried: flow '{}.{}' was deleted or disabled.", execution.getNamespace(), execution.getFlowId());

        Set<String> afterExecutionTaskIds = ListUtils.emptyOnNull(flow.getAfterExecution()).stream()
            .flatMap(flow::allTasksWithChilds)
            .map(Task::getId)
            .collect(Collectors.toSet());
        List<TaskRun> taskRuns = ListUtils.emptyOnNull(execution.getTaskRunList()).stream()
            .map(
                taskRun -> taskRun.getState().isTerminated() || afterExecutionTaskIds.contains(taskRun.getTaskId())
                    ? taskRun
                    : taskRun.withStateAndAttempt(State.Type.KILLED)
            )
            .toList();
        return executor.withExecution(execution.withTaskRunList(taskRuns).withState(State.Type.FAILED), "retryDeletedFlow");
    }

    private Optional<WorkerTaskResult> childWorkerTaskResult(FlowWithSource flow, Execution execution, TaskRun parentTaskRun, RunContext runContext) throws InternalException {
        Task parent = flow.findTaskByTaskId(parentTaskRun.getTaskId());

        if (parent instanceof FlowableTask<?> flowableParent) {

            // first find the normal ended child tasks and send result
            Optional<State.Type> state;
            try {
                state = flowableParent.resolveState(runContext, execution, parentTaskRun);
            } catch (Exception e) {
                // This will lead to the next task being still executed, but at least Kestra will not crash.
                // This is the best we can do, Flowable task should not fail, so it's a kind of panic mode.
                runContext.logger().error("Unable to resolve state from the Flowable task: {}", e.getMessage(), e);
                state = Optional.of(State.Type.FAILED);
            }
            Optional<WorkerTaskResult> endedTask = childWorkerTaskTypeToWorkerTask(
                state,
                parentTaskRun
            );

            if (endedTask.isPresent()) {
                WorkerTaskResult workerTaskResult = endedTask.get();
                // Compute outputs for the parent Flowable task if a terminated state was resolved
                if (workerTaskResult.getTaskRun().getState().isTerminated()) {
                    var outputs = workerTaskResult.getOutputs();
                    try {
                        // as flowable tasks can save outputs during iterative execution, we must merge the maps here
                        Output parentOutputs = flowableParent.outputs(runContext);
                        if (parentOutputs != null) {
                            outputs = MapUtils.merge(outputs, parentOutputs.toMap());
                        }
                    } catch (Exception e) {
                        runContext.logger().error("Unable to resolve outputs from the Flowable task: {}", e.getMessage(), e);
                        outputs = Collections.emptyMap();
                    }

                    if (flowableParent instanceof WorkingDirectory && ListUtils.emptyOnNull(parentTaskRun.getAttempts()).size() > 1) {
                        taskOutputService.replaceOutputs(workerTaskResult.getTaskRun(), outputs);
                    } else {
                        taskOutputService.saveOutputs(workerTaskResult.getTaskRun(), outputs);
                    }

                    // flowable attempt state transition to terminated
                    List<TaskRunAttempt> attempts = Optional.ofNullable(parentTaskRun.getAttempts())
                        .map(ArrayList::new)
                        .orElseGet(ArrayList::new);
                    if (!attempts.isEmpty()) { // can occur on migration from pre-1.2
                        State.Type endedState = endedTask.get().getTaskRun().getState().getCurrent();
                        TaskRunAttempt updated = attempts.getLast().withState(endedState);
                        attempts.set(attempts.size() - 1, updated);
                    }

                    return Optional.of(
                        new WorkerTaskResult(
                            workerTaskResult
                                .getTaskRun()
                                .withAttempts(attempts)
                        )
                    );
                }
                return endedTask;
            }

            // after if the execution is KILLING, we find if all already started tasks if finished
            if (execution.getState().getCurrent() == State.Type.KILLING) {
                // first notified the parent taskRun of killing to avoid new creation of tasks
                if (parentTaskRun.getState().getCurrent() != State.Type.KILLING) {
                    return childWorkerTaskTypeToWorkerTask(
                        Optional.of(State.Type.KILLING),
                        parentTaskRun
                    );
                }

                // Then wait for completion (KILLED or whatever) on child tasks to KILLED the parent one.
                List<ResolvedTask> currentTasks = execution.findTaskDependingFlowState(
                    flowableParent.childTasks(runContext, parentTaskRun),
                    FlowableUtils.resolveTasks(flowableParent.getErrors(), parentTaskRun),
                    FlowableUtils.resolveTasks(flowableParent.getFinally(), parentTaskRun)
                );

                List<TaskRun> taskRunByTasks = execution.findTaskRunByTasks(currentTasks, parentTaskRun);

                if (taskRunByTasks.stream().filter(t -> t.getState().isTerminated()).count() == taskRunByTasks.size()) {
                    // Use withStateAndAttempt so the last attempt gets an end date; withState alone
                    // leaves the attempt in RUNNING, causing the UI to show a stuck duration counter.
                    return Optional.of(new WorkerTaskResult(parentTaskRun.withStateAndAttempt(State.Type.KILLED)));
                }
            }
        }

        return Optional.empty();
    }

    private Optional<WorkerTaskResult> childWorkerTaskTypeToWorkerTask(
        Optional<State.Type> findState,
        TaskRun taskRun) {
        return findState
            .map(throwFunction(type -> new WorkerTaskResult(taskRun.withState(type))));
    }

    /**
     * A flowable can only create a new child task run, via {@code resolveNexts}, or terminate, via
     * {@code resolveState}, when it has no child task run yet or when at least one of its child
     * task runs has terminated — every {@code FlowableUtils.resolveSequentialNexts}/{@code resolveParallelNexts}/
     * {@code resolveWaitForNext}/{@code resolveState} implementation already returns empty/absent
     * otherwise. Checking this upfront avoids building a {@link RunContext} (and its output query)
     * on cycles that can only resolve to nothing.
     * A flowable that runs again after a restart is always resolved, as the restart may have dropped
     * children to create again beside ones that are still running.
     */
    private boolean canChildrenProgress(Execution execution, TaskRun parentTaskRun) {
        if (execution.getTaskRunList() == null) {
            return true;
        }

        List<State.History> histories = parentTaskRun.getState().getHistories();
        if (histories.size() > 1 && histories.get(histories.size() - 2).getState().isTerminated()) {
            return true;
        }

        boolean hasChild = false;
        for (TaskRun taskRun : execution.getTaskRunList()) {
            if (parentTaskRun.getId().equals(taskRun.getParentTaskRunId())) {
                hasChild = true;
                if (taskRun.getState().isTerminated()) {
                    return true;
                }
            }
        }

        return !hasChild;
    }

    private List<TaskRun> childNextsTaskRun(ExecutorContext executor, TaskRun parentTaskRun, RunContext runContext) throws InternalException {
        Task parent = executor.getFlow().findTaskByTaskId(parentTaskRun.getTaskId());
        if (parent instanceof FlowableTask<?> flowableParent) {
            // Count the number of flowable tasks executions, some flowable are being called multiple times,
            // so this is not exactly the number of flowable taskruns but the number of times they are executed.
            metricRegistry
                .counter(MetricRegistry.METRIC_EXECUTOR_FLOWABLE_EXECUTION_COUNT, MetricRegistry.METRIC_EXECUTOR_FLOWABLE_EXECUTION_COUNT_DESCRIPTION, metricRegistry.tags(parent))
                .increment();

            try {
                List<NextTaskRun> nexts = flowableParent.resolveNexts(
                    runContext,
                    executor.getExecution(),
                    parentTaskRun
                );

                if (!nexts.isEmpty()) {
                    List<TaskRun> taskRuns = saveFlowableOutput(nexts, executor);
                    if (Boolean.TRUE.equals(parentTaskRun.getForceExecution())) {
                        return taskRuns.stream()
                            .map(taskRun -> taskRun.withForceExecution(true))
                            .toList();
                    }
                    return taskRuns;
                }
            } catch (ConstraintViolationException e) {
                // An invalid flowable config (e.g. a negative concurrency) is surfaced to the caller,
                // which fails the flowable task run so the execution terminates cleanly.
                throw e;
            } catch (Exception e) {
                log.warn("Unable to resolve the next tasks to run", e);
            }
        }

        return Collections.emptyList();
    }

    private List<TaskRun> saveFlowableOutput(
        List<NextTaskRun> nextTaskRuns,
        ExecutorContext executor) {
        return nextTaskRuns
            .stream()
            .map(throwFunction(t ->
            {
                TaskRun taskRun = t.getTaskRun();

                if (!(t.getTask() instanceof FlowableTask<?> flowableTask)) {
                    return taskRun;
                }
                RunContext runContext = runContextFactory.of(
                    executor.getFlow(),
                    t.getTask(),
                    executor.getExecution(),
                    t.getTaskRun()
                );

                try {
                    Output outputs = flowableTask.outputs(runContext);
                    taskOutputService.saveOutputs(taskRun, outputs);

                } catch (Exception e) {
                    runContext.logger().warn("Unable to save output on taskRun '{}'", taskRun, e);
                }

                return taskRun;
            }))
            .toList();
    }

    private ExecutorContext onEnd(ExecutorContext executor) {
        final FlowWithSource flow = executor.getFlow();

        // For LOOP sub-executions, use computeFinalState(List<ResolvedTask>, TaskRun, boolean, boolean) to compute the final state from the Loop's child tasks directly.
        State.Type finalState;
        if (executor.getExecution().getKind() == ExecutionKind.LOOP && executor.getExecution().getLoopRun() != null) {
            Loop loop = (Loop) flow.findTaskByTaskIdOrNull(executor.getExecution().getLoopRun().taskId());
            if (loop != null) {
                List<ResolvedTask> childTasks = loop.getTasks().stream().map(ResolvedTask::of).toList();
                finalState = executor.getExecution().computeFinalState(childTasks, null, false, false);
            } else {
                finalState = executor.getExecution().computeFinalState(flow);
            }
        } else {
            finalState = executor.getExecution().computeFinalState(flow);
        }

        Execution newExecution = executor.getExecution()
            .withState(finalState);

        if (flow.getOutputs() != null && executor.getExecution().getKind() != ExecutionKind.LOOP) {
            RunContext runContext = runContextFactory.of(executor.getFlow(), executor.getExecution());
            var inputAndOutput = runContext.inputAndOutput();

            try {
                Map<String, Object> outputs = inputAndOutput.renderOutputs(flow.getOutputs());
                outputs = inputAndOutput.typedOutputs(flow, executor.getExecution(), outputs);
                executionOutputService.saveOutputs(runContext.logger(), flow, newExecution, outputs);
            } catch (Exception e) {
                Logs.logExecution(
                    executor.getExecution(),
                    Level.ERROR,
                    "Failed to render output values",
                    e
                );
                runContext.logger().error("Failed to render output values: {}", e.getMessage(), e);
                // the outputs of a killed execution are expected to be missing, and failing it would turn the kill into a retryable failure
                if (finalState != State.Type.KILLED) {
                    newExecution = newExecution.withState(State.Type.FAILED);
                }
            }
        }

        Logs.logExecution(
            newExecution,
            Level.INFO,
            "Flow completed with state {} in {}",
            newExecution.getState().getCurrent(),
            newExecution.getState().humanDuration()
        );

        if (log.isTraceEnabled()) {
            log.trace(newExecution.toString(true));
        }

        metricRegistry
            .counter(MetricRegistry.METRIC_EXECUTOR_EXECUTION_END_COUNT, MetricRegistry.METRIC_EXECUTOR_EXECUTION_END_COUNT_DESCRIPTION, metricRegistry.tags(newExecution))
            .increment();

        metricRegistry
            .timer(MetricRegistry.METRIC_EXECUTOR_EXECUTION_DURATION, MetricRegistry.METRIC_EXECUTOR_EXECUTION_DURATION_DESCRIPTION, metricRegistry.tags(newExecution))
            .record(newExecution.getState().getDurationOrComputeIt());

        return executor.withExecution(newExecution, "onEnd");
    }

    private ExecutorContext handleNext(ExecutorContext executor) throws InternalException {
        List<NextTaskRun> nextTaskRuns;
        if (executor.getExecution().getKind() != ExecutionKind.LOOP) {
            nextTaskRuns = FlowableUtils.resolveSequentialNexts(
                executor.getExecution(),
                ResolvedTask.of(executor.getFlow().getTasks()),
                ResolvedTask.of(executor.getFlow().getErrors()),
                ResolvedTask.of(executor.getFlow().getFinally())
            );
        } else if (executor.getExecution().getLoopRun() != null) { // should always be true but better be safe
            // for LOOP executions: we only execute the loop itself, not the whole execution
            Loop loop = (Loop) executor.getFlow().findTaskByTaskId(executor.getExecution().getLoopRun().taskId());
            // Build a minimal task run representing the Loop in the parent execution so that child task runs get parentTaskRunId set.
            TaskRun loopTaskRun = TaskRun.builder()
                .id(executor.getExecution().getLoopRun().taskRunId())
                .build();
            nextTaskRuns = FlowableUtils.resolveSequentialNexts(
                executor.getExecution(),
                FlowableUtils.resolveTasks(loop.getTasks(), loopTaskRun),
                FlowableUtils.resolveTasks(loop.getErrors(), loopTaskRun),
                FlowableUtils.resolveTasks(loop.getFinally(), loopTaskRun),
                loopTaskRun
            );
        } else {
            // should never happen but better be safe
            return executor;
        }

        if (nextTaskRuns.isEmpty()) {
            return executor;
        }

        return executor.withTaskRun(
            this.saveFlowableOutput(nextTaskRuns, executor),
            "handleNext"
        );
    }

    // NOTE: handleFlowableTask will resolve flowable children, so it must be called before handleWorkerTasks.
    // It will also process flowable tasks custom logic; for flowable tasks that resolve children that are also flowable tasks,
    // this custom logic must also be processed on their children (this is done by calling handleFlowableChildCreated() on them).
    private ExecutorContext handleFlowableTasks(ExecutorContext executor) throws Exception {
        if (executor.getExecution().getTaskRunList() == null) {
            return executor;
        }

        List<TaskRun> nextTaskRuns = new ArrayList<>();
        List<WorkerTaskResult> list = new ArrayList<>();
        List<ExecutionDelay> executionDelays = new ArrayList<>();
        List<TaskRun> onPauseTaskRuns = new ArrayList<>();
        Map<String, State.Type> executionLevelOutcomes = new LinkedHashMap<>();

        for (TaskRun taskRun : executor.getExecution().getTaskRunList()) {
            Task task = executor.getFlow().findTaskByTaskIdOrNull(taskRun.getTaskId());

            // For running flowable tasks: compute both next task runs and the worker task result in a single pass.
            if (taskRun.getState().isRunning() && task instanceof FlowableTask<?> && this.canChildrenProgress(executor.getExecution(), taskRun)) {
                RunContext runContext = runContextFactory.of(executor.getFlow(), task, executor.getExecution(), taskRun);
                try {
                    nextTaskRuns.addAll(this.childNextsTaskRun(executor, taskRun, runContext));
                    Optional<WorkerTaskResult> flowableResult = this.childWorkerTaskResult(executor.getFlow(), executor.getExecution(), taskRun, runContext);
                    if (flowableResult.isPresent()) {
                        Optional<ExecutionDelay> flowableRetry = flowableRetryDelay(executor, task, taskRun, flowableResult.get());
                        if (flowableRetry.isPresent()) {
                            executionDelays.add(flowableRetry.get());
                            executor.withExecution(
                                executor.getExecution()
                                    .withTaskRun(
                                        taskRun.withStateAndAttempt(State.Type.FAILED)
                                            .withState(State.Type.RETRYING)
                                    )
                                    .withState(State.Type.RETRYING),
                                "handleRetryFlowable"
                            );
                            // do NOT add the result: the parent must not terminate
                        } else {
                            list.add(flowableResult.get());
                            TaskRun resolvedTaskRun = flowableResult.get().getTaskRun();
                            if (task instanceof Pause pause && pause.getOnPause() != null && resolvedTaskRun.getState().isPaused()) {
                                onPauseTaskRuns.add(TaskRun.of(executor.getExecution(), FlowableUtils.resolveTasks(List.of(pause.getOnPause()), taskRun).getFirst()));
                            }
                            if (task instanceof PausableTask pausableTask && resolvedTaskRun.getState().isTerminated()) {
                                pausableTask.executionLevelOutcome(runContext, executor.getExecution(), resolvedTaskRun)
                                    .ifPresent(outcome -> executionLevelOutcomes.put(resolvedTaskRun.getId(), outcome));
                            }
                            // fail-fast: a flowable that just resolved to FAILED asks to interrupt its still-running children
                            if (flowableResult.get().getTaskRun().getState().isFailed() && task instanceof OnChildFailureInterface onChildFailure) {
                                this.interruptOnChildFailure(executor, onChildFailure, taskRun, runContext);
                            }
                        }
                    }
                } catch (ConstraintViolationException | InternalException e) {
                    // An invalid flowable configuration fails the flowable task run, which terminates the execution cleanly (failing the execution while the task run stays RUNNING would loop).
                    // An InternalException is thrown when the onChildFailure value is CONTINUE or UNKNOWN, which never trigger an interrupt.
                    runContext.logger().error("Failed to process flowable task {}: {}", taskRun.getId(), e.getMessage(), e);
                    executor.withExecution(executor.getExecution().withTaskRun(taskRun.withState(State.Type.FAILED)), "flowableValidation");
                }
            }

            // For KILLING flowable tasks: only compute worker task result (kill-path) — no new child tasks
            if (taskRun.getState().getCurrent() == State.Type.KILLING && task instanceof FlowableTask<?>) {
                RunContext runContext = runContextFactory.of(executor.getFlow(), task, executor.getExecution(), taskRun);
                this.childWorkerTaskResult(executor.getFlow(), executor.getExecution(), taskRun, runContext).ifPresent(list::add);
            }

            // Handle retry for runnable and flowable tasks
            if (
                !executor.getExecution().getState().isRetrying() &&
                    taskRun.getState().isFailed() &&
                    task != null && task.shouldRetryOnFailure()
            ) {
                Instant nextRetryDate = null;
                AbstractRetry.Behavior behavior = null;

                try {
                    // Case task has a retry
                    if (task.getRetry() != null) {
                        AbstractRetry retry = task.getRetry();
                        behavior = retry.getBehavior();
                        nextRetryDate = behavior.equals(AbstractRetry.Behavior.CREATE_NEW_EXECUTION) ? taskRun.nextRetryDate(retry, executor.getExecution())
                            : taskRun.nextRetryDate(retry);
                    } else {
                        // Case parent task has a retry
                        Task parentTaskWithRetry = searchForParentTaskWithRetry(taskRun, executor);
                        AbstractRetry retry = parentTaskWithRetry != null ? parentTaskWithRetry.getRetry() : null;
                        if (retry != null) {
                            // The parent's errors/finally tasks (e.g. AllowFailure.errors) must complete before the retry timer is allowed to fire.
                            if (
                                !isRetriedAsAWorkingDirectory(taskRun, parentTaskWithRetry, retry, executor)
                                    && retry.getBehavior() != AbstractRetry.Behavior.RETRY_FLOWABLE
                                    && !isErrorOrFinallyHandlingPending(taskRun, parentTaskWithRetry, executor, nextTaskRuns)
                            ) {
                                behavior = retry.getBehavior();
                                nextRetryDate = behavior.equals(AbstractRetry.Behavior.CREATE_NEW_EXECUTION) ? taskRun.nextRetryDate(retry, executor.getExecution())
                                    : taskRun.nextRetryDate(retry);
                                nextRetryDate = behavior.equals(AbstractRetry.Behavior.CREATE_NEW_EXECUTION) ? taskRun.nextRetryDate(retry, executor.getExecution())
                                    : taskRun.nextRetryDate(retry);
                            }
                        }
                        // Case flow has a retry
                        else if (executor.getFlow().getRetry() != null && !isRetriedAsAWorkingDirectory(taskRun, null, executor.getFlow().getRetry(), executor)) {
                            retry = executor.getFlow().getRetry();
                            behavior = retry.getBehavior();
                            nextRetryDate = behavior.equals(AbstractRetry.Behavior.CREATE_NEW_EXECUTION) ? executionService.nextRetryDate(retry, executor.getExecution())
                                : taskRun.nextRetryDate(retry);
                        }
                    }
                } catch (DateTimeException | ArithmeticException e) {
                    throw new InternalException("The retry interval or maxDuration is out of the supported range.", e);
                }

                if (nextRetryDate != null) {
                    boolean createNewExecution = behavior.equals(AbstractRetry.Behavior.CREATE_NEW_EXECUTION);
                    ExecutionDelay.ExecutionDelayBuilder executionDelayBuilder = ExecutionDelay.builder()
                        .taskRunId(taskRun.getId())
                        .executionId(executor.getExecution().getId())
                        .date(nextRetryDate)
                        .state(State.Type.RUNNING)
                        .delayType(createNewExecution ? ExecutionDelay.DelayType.RESTART_FAILED_FLOW : ExecutionDelay.DelayType.RESTART_FAILED_TASK);
                    executionDelays.add(executionDelayBuilder.build());
                    executor.withExecution(
                        createNewExecution ? executionService.markWithTaskRunAs(executor.getExecution(), taskRun.getId(), State.Type.RETRIED, true)
                            : executionService.markWithTaskRunAs(executor.getExecution(), taskRun.getId(), State.Type.RETRYING, false),
                        "handleRetryTask"
                    );
                    // Prevent workerTaskResult from flowable tasks to be sent because one of its children is retrying
                    if (taskRun.getParentTaskRunId() != null) {
                        list = list.stream().filter(workerTaskResult -> !workerTaskResult.getTaskRun().getId().equals(taskRun.getParentTaskRunId()))
                            .collect(Collectors.toCollection(ArrayList::new));
                    }
                }
            }

            // handle flowable tasks Executor custom logic
            if (task instanceof FlowableTask<?>) {
                try {
                    ExecutorContext finalExecutor = executor;
                    switch (task) {
                        case LoopUntil waitFor when taskRun.getState().getCurrent() == State.Type.RUNNING -> {
                            if (waitFor.childTaskRunExecuted(executor.getExecution(), taskRun)) {
                                Map<String, Object> previousOutput = taskOutputService.getOutputs(taskRun);
                                RunContext runContext = runContextFactory.of(executor.getFlow(), task, executor.getExecution().withTaskRun(taskRun), taskRun);
                                Instant nextDate = waitFor.nextExecutionDate(runContext, executor.getExecution(), taskRun);
                                if (nextDate != null) {
                                    Output newOutput = waitFor.outputs(previousOutput);
                                    taskOutputService.saveOutputs(taskRun, newOutput);
                                    executionDelays.add(
                                        ExecutionDelay.builder()
                                            .taskRunId(taskRun.getId())
                                            .executionId(executor.getExecution().getId())
                                            .date(nextDate)
                                            .state(State.Type.RUNNING)
                                            .delayType(ExecutionDelay.DelayType.CONTINUE_FLOWABLE)
                                            .build()
                                    );
                                    Execution execution = executionService.pauseFlowable(executor.getExecution(), taskRun);
                                    executor.withExecution(execution, "pauseLoop");
                                } else {
                                    executor.withExecution(executor.getExecution().withTaskRun(taskRun), "handleWaitFor");
                                }
                            }
                        }
                        case Loop loop -> {
                            if (!loop.isMySubExecution(executor.getExecution(), taskRun)) {
                                if (taskRun.getState().getCurrent() == State.Type.CREATED) {
                                    this.handleLoopCreated(executor, loop, taskRun);
                                } else if (taskRun.getState().getCurrent() == State.Type.RESTARTED) {
                                    var histories = taskRun.getState().getHistories();

                                    boolean automaticRetry = histories.size() > 1
                                        && histories.get(histories.size() - 2).getState() == State.Type.RETRYING;

                                    List<Execution> subExecutionsToRestart;
                                    if (automaticRetry) {
                                        Optional<List<Execution>> recorded = takeRetryIterations(taskRun);

                                        subExecutionsToRestart = recorded.orElseGet(() -> executionService
                                            .findFailingLoopSubExecutions(finalExecutor.getExecution(), taskRun));
                                    } else {
                                        subExecutionsToRestart = executionService.findLastFailingLoopSubExecution(executor.getExecution(), taskRun).stream().toList();
                                    }

                                    if (!subExecutionsToRestart.isEmpty()) {
                                        for (Execution subExecution : subExecutionsToRestart) {
                                            revertLoopIterationTermination(taskRun, subExecution.getState().getCurrent());

                                            Execution restarted = automaticRetry
                                                ? subExecution
                                                .withMetadata(subExecution.getMetadata().withTaskRunStatistic(null))
                                                .withTaskRunList(new ArrayList<>())
                                                .withState(State.Type.RESTARTED)
                                                : executionService.restart(subExecution, executor.getFlow(), null);

                                            executor.withLoopExecution(restarted, "restartLoopExecution");
                                        }

                                        executor.withExecution(executor.getExecution().withTaskRun(taskRun.run()), "handleLoop");
                                    } else if (automaticRetry) {
                                        RunContext runContext = runContextFactory.of(executor.getFlow(), task, executor.getExecution(), taskRun);

                                        // nothing to restart counts as one more failed attempt: record it so maxAttempts is eventually reached
                                        TaskRun failedTaskRun = taskRun.run().withStateAndAttempt(State.Type.FAILED);
                                        Instant nextRetryDate = failedTaskRun.nextRetryDate(task.getRetry());
                                        if (nextRetryDate != null) {
                                            runContext.logger().warn("No failed loop iteration found for task run {}, retrying again", taskRun.getId());
                                            executor.withExecution(
                                                executor.getExecution()
                                                    .withTaskRun(failedTaskRun.withState(State.Type.RETRYING))
                                                    .withState(State.Type.RETRYING),
                                                "handleLoop"
                                            );
                                            executionDelays.add(
                                                ExecutionDelay.builder()
                                                    .taskRunId(taskRun.getId())
                                                    .executionId(executor.getExecution().getId())
                                                    .date(nextRetryDate)
                                                    .state(State.Type.RUNNING)
                                                    .delayType(ExecutionDelay.DelayType.RESTART_FLOWABLE)
                                                    .build()
                                            );
                                        } else {
                                            runContext.logger().error("No failed loop iteration found for task run {}, retries exhausted", taskRun.getId());
                                            State.Type finalState = task.isAllowFailure()
                                                ? (task.isAllowWarning() ? State.Type.SUCCESS : State.Type.WARNING)
                                                : State.Type.FAILED;
                                            executor.withExecution(executor.getExecution().withTaskRun(failedTaskRun.withState(finalState)), "handleLoop");
                                        }
                                    } else {
                                        RunContext runContext = runContextFactory.of(
                                            executor.getFlow(),
                                            task,
                                            executor.getExecution(),
                                            taskRun
                                        );

                                        runContext.logger().error(
                                            "No restartable loop sub-execution found for task run {} — marking loop as FAILED",
                                            taskRun.getId()
                                        );

                                        executor.withExecution(
                                            executor.getExecution().withTaskRun(taskRun.withState(State.Type.FAILED)),
                                            "handleLoop"
                                        );
                                    }
                                }
                            }
                        }
                        default -> {
                            // not all flowable tasks have custom Executor logic
                        }
                    }
                } catch (Exception e) {
                    RunContext runContext = runContextFactory.of(executor.getFlow(), task, executor.getExecution(), taskRun);
                    runContext.logger().error("Failed to process flowable task {}: {}", taskRun.getId(), e.getMessage(), e);
                    executor.withExecution(
                        executor.getExecution()
                            .withTaskRun(taskRun.withState(State.Type.FAILED)),
                        "handleChildWorkerTaskResult"
                    );
                }
            }

            // If the task is retrying
            // make sure that the workerTaskResult of the parent task is not sent
            if (taskRun.getState().isRetrying() && taskRun.getParentTaskRunId() != null) {
                list = list.stream().filter(workerTaskResult -> !workerTaskResult.getTaskRun().getId().equals(taskRun.getParentTaskRunId()))
                    .collect(Collectors.toCollection(ArrayList::new));
            }

            // If the task is a flowable and is terminated, check that all children flowable tasks are terminated.
            // This may not be the case for parallel flowable tasks like Parallel, Dag, ...
            // After a failed task, some child flowable may not be correctly terminated.
            // Restricted to flowable children on purpose (fixes #6780's original intent): a leaf task
            // run that is still running is genuinely in progress on a worker and will report its own terminal state.
            if (task instanceof FlowableTask<?> && taskRun.getState().isTerminated()) {
                FlowWithSource flow = executor.getFlow();
                List<TaskRun> updated = executor.getExecution().findChildren(taskRun).stream()
                    .filter(child -> !child.getState().isTerminated())
                    .filter(child -> flow.findTaskByTaskIdOrNull(child.getTaskId()) instanceof FlowableTask<?>)
                    .filter(child -> !(task instanceof Pause pause && pause.isOnPause(child)))
                    .map(throwFunction(child -> child.withState(taskRun.getState().getCurrent())))
                    .toList();
                if (!updated.isEmpty()) {
                    Execution execution = executor.getExecution();
                    for (TaskRun child : updated) {
                        execution = execution.withTaskRun(child);
                    }
                    executor = executor.withExecution(execution, "handledTerminatedFlowableTasks");
                }
            }
        }

        if (!nextTaskRuns.isEmpty()) {
            executor.withTaskRun(nextTaskRuns, "handleFlowableTasks");
            // A flowable child that is a flowable task itself needs to have its custom CREATED logic runs right away, on this same pass's
            // newly merged children, since it is invisible to the for-loop above (only merged after it completes),
            // otherwise it would sit CREATED in front of handleWorkerTasks' generic CREATED->RUNNING transition below.
            for (TaskRun nextTaskRun : nextTaskRuns) {
                this.handleFlowableChildCreated(executor, nextTaskRun);
            }
        }

        metricRegistry
            .counter(
                MetricRegistry.METRIC_EXECUTOR_EXECUTION_DELAY_CREATED_COUNT, MetricRegistry.METRIC_EXECUTOR_EXECUTION_DELAY_CREATED_COUNT_DESCRIPTION,
                metricRegistry.tags(executor.getExecution())
            )
            .increment(executionDelays.size());

        executor.withWorkerTaskDelays(executionDelays, "handleChildWorkerTaskDelay");

        if (list.isEmpty()) {
            return executor;
        }

        if (!onPauseTaskRuns.isEmpty()) {
            executor.withTaskRun(onPauseTaskRuns, "handlePauses");
        }

        executor = this.handlePausedDelay(executor, list);

        this.addWorkerTaskResults(executor, list);

        executor = this.handleExecutionLevelOutcomes(executor, executionLevelOutcomes);

        boolean pausedThisPass = list.stream().anyMatch(workerTaskResult -> workerTaskResult.getTaskRun().getState().getCurrent() == State.Type.PAUSED);
        return this.handlePauseState(executor, pausedThisPass);
    }

    /** Applied once the results are merged, so the terminating cascade starts from the pausable task run's own terminal state. */
    private ExecutorContext handleExecutionLevelOutcomes(ExecutorContext executor, Map<String, State.Type> outcomes) throws QueueException, InternalException {
        for (Map.Entry<String, State.Type> outcome : outcomes.entrySet()) {
            if (executor.getExecution().getState().isTerminated() || executor.getExecution().getState().getCurrent() == State.Type.KILLING) {
                break;
            }

            if (outcome.getValue() == State.Type.KILLED) {
                Execution killing = executionService.kill(executor.getExecution(), executor.getFlow(), Optional.empty());
                executor.withExecution(killing, "handleExecutionLevelOutcomes");
                killQueue.emit(
                    ExecutionKilledExecution.builder()
                        .state(ExecutionKilled.State.REQUESTED)
                        .executionId(killing.getId())
                        .isOnKillCascade(true)
                        .tenantId(killing.getTenantId())
                        .build()
                );
            } else {
                TaskRun current = executor.getExecution().findTaskRunByTaskRunId(outcome.getKey());
                Execution cascaded = executor.getExecution().withTaskRunStateCascaded(current, outcome.getValue());
                if (this.canRunFlowFinally(executor, cascaded)) {
                    executor.withExecution(cascaded, "handleExecutionLevelOutcomes");
                    executor.withTaskRun(this.skippedFlowTaskRuns(cascaded, executor.getFlow()), "handleExecutionLevelOutcomes");
                } else {
                    executor.withExecution(this.withUnfinishedFlowableTaskRuns(cascaded, executor.getFlow(), outcome.getValue()).withState(outcome.getValue()), "handleExecutionLevelOutcomes");
                }
            }
        }

        return executor;
    }

    // With a sibling still running or paused, the flow could not reach its finally, so the execution is terminated directly.
    private boolean canRunFlowFinally(ExecutorContext executor, Execution cascaded) {
        return executor.getExecution().getKind() != ExecutionKind.LOOP
            && !ListUtils.isEmpty(executor.getFlow().getFinally())
            && ListUtils.emptyOnNull(cascaded.getTaskRunList()).stream().allMatch(t -> t.getState().isTerminated());
    }

    // A terminated execution is no longer processed, so a flowable left running would never resolve; worker task runs still report their own end.
    private Execution withUnfinishedFlowableTaskRuns(Execution execution, FlowWithSource flow, State.Type state) throws InternalException {
        Execution ended = execution;
        for (TaskRun taskRun : ListUtils.emptyOnNull(execution.getTaskRunList())) {
            if (!taskRun.getState().isTerminated() && flow.findTaskByTaskIdOrNull(taskRun.getTaskId()) instanceof FlowableTask<?>) {
                ended = ended.withTaskRun(taskRun.withState(state));
            }
        }
        return ended;
    }

    private List<TaskRun> skippedFlowTaskRuns(Execution execution, FlowWithSource flow) {
        return flow.getTasks().stream()
            .filter(task -> execution.findTaskRunsByTaskId(task.getId()).isEmpty())
            .map(task -> TaskRun.of(execution, ResolvedTask.of(task)).withState(State.Type.SKIPPED))
            .toList();
    }

    /** Runs {@link PausableTask#created} for a task run that is about to run; the caller has already ruled out a false runIf. */
    public void pausableCreated(FlowWithSource flow, Execution execution, PausableTask pausableTask, TaskRun taskRun, RunContext runContext) throws Exception {
        Map<String, Object> outputs = pausableTask.created(flow, execution, taskRun, runContext);
        if (!outputs.isEmpty()) {
            taskOutputService.saveOutputs(taskRun, MapUtils.merge(taskOutputService.getOutputs(taskRun), outputs));
        }
    }

    /**
     * Determines whether a flowable should be retried and creates a delay to restart it from the beginning.
     */
    private Optional<ExecutionDelay> flowableRetryDelay(ExecutorContext executor, Task task, TaskRun taskRun, WorkerTaskResult result) {
        AbstractRetry retry = task instanceof WorkingDirectory ? workingDirectoryRetry(executor, task, taskRun) : task.getRetry();

        // a WorkingDirectory can only run again as a whole, since its folder is deleted once it ends
        if (
            retry == null
                || retry.getBehavior() != AbstractRetry.Behavior.RETRY_FLOWABLE && !(task instanceof WorkingDirectory)
                || retry.getBehavior() == AbstractRetry.Behavior.CREATE_NEW_EXECUTION
                || !result.getTaskRun().getState().isTerminated()
        ) {
            return Optional.empty();
        }

        // allowFailure / AllowFailure can resolve the flowable to WARNING or SUCCESS even though a child failed,
        // so decide from the children rather than from the flowable's resolved state
        boolean childFailed = executor.getExecution().findChildren(taskRun).stream()
            .anyMatch(child -> child.getState().isFailed());
        if (!childFailed) {
            return Optional.empty();
        }

        // null once maxAttempts / maxDuration is reached, so the flowable then terminates normally
        Instant nextRetryDate = taskRun.nextRetryDate(retry);
        if (nextRetryDate == null) {
            return Optional.empty();
        }

        return Optional.of(
            ExecutionDelay.builder()
                .taskRunId(taskRun.getId())
                .executionId(executor.getExecution().getId())
                .date(nextRetryDate)
                .state(State.Type.RUNNING)
                .delayType(ExecutionDelay.DelayType.RESTART_FLOWABLE)
                .build()
        );
    }

    /**
     * Runs the CREATED-only part of a flowable's custom executor logic (Loop's sub-execution spawning)
     * for a flowable child {@link #handleFlowableTasks} just created this pass.
     */
    private void handleFlowableChildCreated(ExecutorContext executor, TaskRun taskRun) throws InternalException {
        Task task = executor.getFlow().findTaskByTaskIdOrNull(taskRun.getTaskId());
        try {
            if (task instanceof Loop loop && !loop.isMySubExecution(executor.getExecution(), taskRun) && taskRun.getState().getCurrent() == State.Type.CREATED) {
                this.handleLoopCreated(executor, loop, taskRun);
            }
        } catch (Exception e) {
            RunContext runContext = runContextFactory.of(executor.getFlow(), task, executor.getExecution(), taskRun);
            runContext.logger().error("Failed to process flowable task {}: {}", taskRun.getId(), e.getMessage(), e);
            executor.withExecution(
                executor.getExecution()
                    .withTaskRun(taskRun.withState(State.Type.FAILED)),
                "handleChildWorkerTaskResult"
            );
        }
    }

    /**
     * Initializes a {@link Loop} task run the moment it is CREATED: resolves its values, records the iteration
     * bookkeeping in its outputs, and either spawns one sub-execution per iteration (moving the task run to
     * RUNNING) or, for an empty loop, ends it immediately as SUCCESS.
     */
    private void handleLoopCreated(ExecutorContext executor, Loop loop, TaskRun taskRun) throws InternalException, IOException {
        RunContext runContext = runContextFactory.of(executor.getFlow(), loop, executor.getExecution(), taskRun);
        // a Loop whose runIf is false is skipped when its worker task is handled: don't start any iteration
        if (!TruthUtils.isTruthy(runContext.render(loop.getRunIf()))) {
            return;
        }

        var valuesUri = FlowableUtils.resolveLoopValuesUri(runContext, loop.getValues());
        int iterationCount;

        if (valuesUri.isPresent()) {
            var init = loop.initFromUri(runContext, valuesUri.get());
            iterationCount = init.totalCount();

            // save the iteration information in outputs to know how many loop iterations we already triggered
            taskOutputService.saveOutputs(
                taskRun, Map.of(
                    Loop.ITERATION_COUNT_OUTPUT, iterationCount,
                    Loop.RUNNING_ITERATIONS_OUTPUT, init.limit(),
                    Loop.TERMINATED_ITERATIONS_OUTPUT, HashMap.newHashMap(6),
                    Loop.NEXT_OFFSET_OUTPUT, init.nextOffset()
                )
            );
            for (int i = 0; i < init.values().size(); i++) {
                var loopExecution = executor.getExecution().loopExecution(taskRun, i, null, init.values().get(i), loop.getParseValues(), true);
                executor.withLoopExecution(loopExecution, "handleLoopExecution");
            }
        } else {
            var init = loop.initFromValues(runContext);
            iterationCount = init.totalCount();
            // save the iteration information in outputs to know how many loop iterations we already triggered
            taskOutputService.saveOutputs(
                taskRun, Map.of(
                    Loop.ITERATION_COUNT_OUTPUT, iterationCount,
                    Loop.RUNNING_ITERATIONS_OUTPUT, init.limit(),
                    Loop.TERMINATED_ITERATIONS_OUTPUT, HashMap.newHashMap(6)
                )
            );

            if (iterationCount > 0) {
                if (init.values().isLeft()) {
                    List<String> values = init.values().getLeft();
                    for (int i = 0; i < init.limit(); i++) {
                        var loopExecution = executor.getExecution().loopExecution(taskRun, i, null, values.get(i), loop.getParseValues(), false);
                        executor.withLoopExecution(loopExecution, "handleLoopExecution");
                    }
                } else {
                    List<Pair<String, String>> values = init.values().getRight();
                    for (int i = 0; i < init.limit(); i++) {
                        var value = values.get(i);
                        var loopExecution = executor.getExecution().loopExecution(taskRun, i, value.getKey(), value.getValue(), loop.getParseValues(), false);
                        executor.withLoopExecution(loopExecution, "handleLoopExecution");
                    }
                }

                executor.withExecution(
                    executor.getExecution()
                        .withTaskRun(taskRun.run()),
                    "handleLoop"
                );
            }
        }

        if (iterationCount == 0) {
            if (!ListUtils.isEmpty(loop.getOutputs())) {
                Map<String, Object> current = new HashMap<>(taskOutputService.getOutputs(taskRun));
                current.put(Loop.OUTPUTS_OUTPUT, Collections.emptyList());
                taskOutputService.saveOutputs(taskRun, current);
            }
            executor.withExecution(
                executor.getExecution()
                    .withTaskRun(taskRun.withState(State.Type.SUCCESS)),
                "handleLoop"
            );
        }
    }

    /**
     * Undoes the terminal-state bookkeeping {@link io.kestra.executor.handler.LoopExecutionEventMessageHandler}
     * recorded for a loop iteration that terminated the loop in error, before that iteration is restarted.
     * Without this, the retry's own terminal event would be merged on top of the stale one, double-counting
     * the iteration in {@link Loop#TERMINATED_ITERATIONS_OUTPUT} and corrupting the running-iteration count
     * used to compute the next iteration index.
     */
    private void revertLoopIterationTermination(TaskRun loopTaskRun, State.Type terminatedState) throws InternalException {
        Map<String, Object> outputs = taskOutputService.getOutputs(loopTaskRun);
        if (!outputs.containsKey(Loop.RUNNING_ITERATIONS_OUTPUT) || !outputs.containsKey(Loop.TERMINATED_ITERATIONS_OUTPUT)) {
            return;
        }

        int runningIterations = (Integer) outputs.get(Loop.RUNNING_ITERATIONS_OUTPUT);
        @SuppressWarnings("unchecked")
        Map<String, Integer> terminatedByState = new HashMap<>((Map<String, Integer>) outputs.get(Loop.TERMINATED_ITERATIONS_OUTPUT));
        terminatedByState.computeIfPresent(terminatedState.name(), (state, count) -> count > 1 ? count - 1 : null);

        outputs.put(Loop.RUNNING_ITERATIONS_OUTPUT, runningIterations + 1);
        outputs.put(Loop.TERMINATED_ITERATIONS_OUTPUT, terminatedByState);
        taskOutputService.saveOutputs(loopTaskRun, outputs);
    }

    private Optional<List<Execution>> takeRetryIterations(TaskRun loopTaskRun) throws InternalException {
        Map<String, Object> outputs = taskOutputService.getOutputs(loopTaskRun);
        Object recorded = outputs.remove(Loop.RETRY_ITERATIONS_OUTPUT);

        if (recorded == null) {
            return Optional.empty();
        }

        taskOutputService.saveOutputs(loopTaskRun, outputs);

        @SuppressWarnings("unchecked")
        List<String> ids = (List<String>) recorded;

        List<Execution> iterations = ids.stream()
            .distinct()
            .map(executionStateStore::findByIdWithoutAcl)
            .filter(Objects::nonNull)
            .filter(iteration -> iteration.getState().getCurrent() == State.Type.FAILED)
            .toList();

        return Optional.of(iterations);
    }

    /**
     * The direct child whose failure made {@code parentTaskRun} fail: the sibling named to the task runs it interrupts.
     */
    private static String failedChildTaskId(Execution execution, TaskRun parentTaskRun) {
        return ListUtils.emptyOnNull(execution.getTaskRunList()).stream()
            .filter(taskRun -> parentTaskRun.getId().equals(taskRun.getParentTaskRunId()) && taskRun.getState().isFailed())
            .map(TaskRun::getTaskId)
            .findFirst()
            .orElse(parentTaskRun.getTaskId());
    }

    /**
     * Interrupts every still-running task run in the task subtree so they don't keep executing on an already-failed branch.
     * Send an {@link ExecutionKilledTaskRuns} event to the Worker to interrupt the non-terminated task runs.
     */
    private void interruptOnChildFailure(ExecutorContext executor, OnChildFailureInterface onChildFailure, TaskRun parentTaskRun, RunContext runContext) throws InternalException {
        OnChildFailureInterface.OnChildFailure config = runContext.render(onChildFailure.getOnChildFailure())
            .as(OnChildFailureInterface.OnChildFailure.class)
            .orElse(OnChildFailureInterface.OnChildFailure.CONTINUE);
        if (config == OnChildFailureInterface.OnChildFailure.CONTINUE) {
            return;
        }

        List<TaskRun> nonTerminated = onChildFailure.nonTerminatedChildrenTaskRuns(executor.getExecution(), parentTaskRun);
        if (nonTerminated.isEmpty()) {
            return;
        }

        State.Type targetState = config.toTaskRunState();
        String failedSibling = failedChildTaskId(executor.getExecution(), parentTaskRun);
        List<String> leafTaskRunIds = new ArrayList<>();
        List<WorkerTaskResult> resolvedFlowables = new ArrayList<>();

        for (TaskRun descendant : nonTerminated) {
            Task descendantTask = executor.getFlow().findTaskByTaskIdOrNull(descendant.getTaskId());
            if (descendantTask instanceof FlowableTask<?>) {
                // A flowable task has no worker job of its own to interrupt: resolve it directly to the configured state.
                // Its own descendants are covered independently in this same loop, since nonTerminatedChildrenTaskRuns() is already fully recursive.
                // A StatefulTask that was waiting gets no attempt: a finished one would make a restart believe that it failed by itself.
                boolean isWaiting = descendantTask instanceof StatefulTask && (descendant.lastAttempt() == null || descendant.getState().isPaused());
                resolvedFlowables.add(new WorkerTaskResult(isWaiting ? descendant.resetAttempts().withState(targetState) : descendant.withStateAndAttempt(targetState)));
            } else {
                leafTaskRunIds.add(descendant.getId());
            }
            // No worker job or state transition of its own records why the task stopped: without this the task run
            // shows a terminal state with no log line naming the sibling that failed. Logged on the interrupted task
            // run itself so an operator looking at it sees the cause inline.
            RunContext childRunContext = descendantTask != null
                ? runContextFactory.of(executor.getFlow(), descendantTask, executor.getExecution(), descendant)
                : runContextFactory.of(executor.getFlow(), executor.getExecution());
            childRunContext.logger().warn("Task terminated because sibling task '{}' failed", failedSibling);
        }

        if (!resolvedFlowables.isEmpty()) {
            this.addWorkerTaskResults(executor, resolvedFlowables);
        }

        if (!leafTaskRunIds.isEmpty()) {
            try {
                killQueue.emit(
                    ExecutionKilledTaskRuns.builder()
                        .tenantId(parentTaskRun.getTenantId())
                        .executionId(parentTaskRun.getExecutionId())
                        .taskRunIds(leafTaskRunIds)
                        .taskRunState(targetState)
                        .state(ExecutionKilled.State.EXECUTED)
                        .build()
                );
            } catch (QueueException e) {
                log.error("Unable to interrupt task runs {} after child failure", leafTaskRunIds, e);
            }
        }
    }

    /**
     * Resolves the Worker Queue of a task. The tasks of a WorkingDirectory take the one of their WorkingDirectory, since
     * they all run on the worker holding its folder.
     */
    public Optional<WorkerQueueRouting> resolveWorkerQueue(Flow flow, Execution execution, WorkerTask workerTask, RunContext runContext)
        throws NoMatchingWorkerQueueException, IllegalVariableEvaluationException {
        WorkerTask routed = Optional.ofNullable(workerTask.getWorkingDirectoryId())
            .flatMap(execution::findTaskRunByTaskRunIdIfPresent)
            .map(workingDirectory -> flow.findTaskByTaskIdOrNull(workingDirectory.getTaskId()))
            .map(workerTask::withTask)
            .orElse(workerTask);
        return workerQueueService.resolveWorkerQueueForJob(flow, routed, runContext);
    }

    private Optional<TaskRun> enclosingWorkingDirectory(TaskRun taskRun, ExecutorContext executor) {
        Optional<TaskRun> parent = Optional.ofNullable(taskRun.getParentTaskRunId())
            .flatMap(id -> executor.getExecution().findTaskRunByTaskRunIdIfPresent(id));
        while (parent.isPresent()) {
            if (executor.getFlow().findTaskByTaskIdOrNull(parent.get().getTaskId()) instanceof WorkingDirectory) {
                return parent;
            }
            parent = Optional.ofNullable(parent.get().getParentTaskRunId())
                .flatMap(id -> executor.getExecution().findTaskRunByTaskRunIdIfPresent(id));
        }
        return Optional.empty();
    }

    /**
     * Whether a retry set on the given owner, or on the flow when it is null, runs a WorkingDirectory holding the task
     * again as a whole: its finally deletes the folder before a retry of the task alone could fire.
     */
    private boolean isRetriedAsAWorkingDirectory(TaskRun taskRun, @Nullable Task retryOwner, AbstractRetry retry, ExecutorContext executor) {
        if (retry.getBehavior() == AbstractRetry.Behavior.CREATE_NEW_EXECUTION) {
            return false;
        }
        Task parent = executor.getFlow().findParentTasksByTaskId(taskRun.getTaskId());
        while (parent != null && (retryOwner == null || !parent.getId().equals(retryOwner.getId()))) {
            if (parent instanceof WorkingDirectory) {
                return true;
            }
            parent = executor.getFlow().findParentTasksByTaskId(parent.getId());
        }
        return parent instanceof WorkingDirectory;
    }

    /**
     * The retry of a WorkingDirectory: its own, or the one set above it that its tasks leave to it.
     */
    private AbstractRetry workingDirectoryRetry(ExecutorContext executor, Task workingDirectory, TaskRun taskRun) {
        if (workingDirectory.getRetry() != null) {
            return workingDirectory.getRetry();
        }
        Task retryOwner = searchForParentTaskWithRetry(taskRun, executor);
        AbstractRetry inherited = retryOwner != null ? retryOwner.getRetry() : executor.getFlow().getRetry();
        return inherited == null || inherited.getBehavior() == AbstractRetry.Behavior.RETRY_FLOWABLE ? null : inherited;
    }

    private Task searchForParentTaskWithRetry(TaskRun taskRun, ExecutorContext executor) {
        // search in all parents, recursively
        if (taskRun.getParentTaskRunId() != null) {
            String taskId = taskRun.getTaskId();
            Task parentTask;
            do {
                parentTask = executor.getFlow().findParentTasksByTaskId(taskId);
                if (parentTask instanceof Pause pause && pause.isOnPause(taskId)) {
                    return null;
                }
                if (parentTask != null) {
                    taskId = parentTask.getId();
                }
            } while (parentTask != null && parentTask.getRetry() == null);

            return parentTask;
        }

        return null;
    }

    /**
     * Whether the errors/finally branch of the flowable task owning the retry still has non-terminal task runs
     * for the current failure. Used to prevent a retry timer from firing before those tasks terminate.
     * <p>
     * Known scope limitation: only gates the case where the failing task's <b>direct</b> parent is the flowable
     * owning the retry (mirroring the same direct-parent-only assumption already made by
     * {@link ExecutionService#retryTask}, which purges errors/finally task runs the same way). If the retry is
     * owned by a grandparent flowable further up the tree, this check does not apply.
     */
    private boolean isErrorOrFinallyHandlingPending(TaskRun taskRun, Task parentTaskWithRetry, ExecutorContext executor, List<TaskRun> nextTaskRuns) {
        if (!(parentTaskWithRetry instanceof FlowableTask<?> flowableTask) || taskRun.getParentTaskRunId() == null) {
            return false;
        }

        Optional<TaskRun> directParentTaskRun = ListUtils.emptyOnNull(executor.getExecution().getTaskRunList()).stream()
            .filter(t -> t.getId().equals(taskRun.getParentTaskRunId()))
            .findFirst();

        if (directParentTaskRun.isEmpty() || !directParentTaskRun.get().getTaskId().equals(parentTaskWithRetry.getId())) {
            return false;
        }

        Set<String> errorAndFinallyTaskIds = Stream.concat(
            ListUtils.emptyOnNull(flowableTask.getErrors()).stream(),
            ListUtils.emptyOnNull(flowableTask.getFinally()).stream()
        )
            .map(Task::getId)
            .collect(Collectors.toSet());

        if (errorAndFinallyTaskIds.isEmpty()) {
            return false;
        }

        String parentTaskRunId = directParentTaskRun.get().getId();

        // The errors/finally children may have just been resolved earlier in this same handleFlowableTasks pass, but not merged into the execution yet.
        // Check the pending list too, otherwise the very first failure would see no sibling task run at all and wrongly conclude "not pending".
        boolean justResolvedThisPass = nextTaskRuns.stream()
            .anyMatch(t -> parentTaskRunId.equals(t.getParentTaskRunId()) && errorAndFinallyTaskIds.contains(t.getTaskId()));
        if (justResolvedThisPass) {
            return true;
        }

        return executor.getExecution().getTaskRunList().stream()
            .filter(t -> parentTaskRunId.equals(t.getParentTaskRunId()))
            .filter(t -> errorAndFinallyTaskIds.contains(t.getTaskId()))
            .anyMatch(t -> !t.getState().isTerminated());
    }

    private ExecutorContext handlePausedDelay(ExecutorContext executor, List<WorkerTaskResult> workerTaskResults) throws InternalException, QueueException {
        if (
            workerTaskResults
                .stream()
                .noneMatch(workerTaskResult -> workerTaskResult.getTaskRun().getState().getCurrent() == State.Type.PAUSED)
        ) {
            return executor;
        }

        List<ExecutionDelay> list = workerTaskResults
            .stream()
            .filter(workerTaskResult -> workerTaskResult.getTaskRun().getState().getCurrent() == State.Type.PAUSED)
            .map(throwFunction(workerTaskResult ->
            {
                Task task = executor.getFlow().findTaskByTaskId(workerTaskResult.getTaskRun().getTaskId());

                if (task instanceof PausableTask pausableTask) {
                    RunContext runContext = runContextFactory.of(executor.getFlow(), task, executor.getExecution(), workerTaskResult.getTaskRun());
                    Optional<ExecutionDelay> delay = pausableTask.pauseDelay(workerTaskResult.getTaskRun(), runContext);

                    Map<String, Object> pausedOutputs = pausableTask.pausedOutputs(runContext, delay);
                    if (!pausedOutputs.isEmpty()) {
                        Map<String, Object> current = taskOutputService.getOutputs(workerTaskResult.getTaskRun());
                        taskOutputService.saveOutputs(workerTaskResult.getTaskRun(), MapUtils.merge(current, pausedOutputs));
                    }

                    return delay.orElse(null);
                }

                return null;
            }))
            .filter(Objects::nonNull)
            .toList();

        if (executor.getExecution().getState().getCurrent() != State.Type.PAUSED) {
            workerTaskResults
                .stream()
                .filter(workerTaskResult -> workerTaskResult.getTaskRun().getState().getCurrent() == State.Type.PAUSED)
                .forEach(Rethrow.throwConsumer(workerTaskResult ->
                {
                    try {
                        Task task = executor.getFlow().findTaskByTaskId(workerTaskResult.getTaskRun().getTaskId());
                        pausedTaskNotifier.taskPaused(executor.getFlow(), executor.getExecution(), workerTaskResult.getTaskRun(), task);
                    } catch (Exception e) {
                        log.warn("Unable to notify paused task '{}' for execution '{}'", workerTaskResult.getTaskRun().getTaskId(), executor.getExecution().getId(), e);
                    }
                }));
        }

        return executor.withWorkerTaskDelays(list, "handlePausedDelay");
    }

    /** A PAUSING task run gates the pause (unlike Pause's fire-and-forget onPause): the execution stays PAUSING until none is left. */
    private ExecutorContext handlePauseState(ExecutorContext executor, boolean pausedThisPass) throws QueueException {
        State.Type current = executor.getExecution().getState().getCurrent();
        if (executor.getExecution().getState().isTerminated() || current == State.Type.KILLING) {
            return executor;
        }

        if (executor.getExecution().getTaskRunList().stream().anyMatch(taskRun -> taskRun.getState().getCurrent() == State.Type.PAUSING)) {
            return current == State.Type.RUNNING ? executor.withExecution(executor.getExecution().withState(State.Type.PAUSING), "handlePauseState") : executor;
        }

        boolean pause = pausedThisPass
            ? current != State.Type.PAUSED
            : current == State.Type.PAUSING && executor.getExecution().getTaskRunList().stream().anyMatch(taskRun -> taskRun.getState().getCurrent() == State.Type.PAUSED);

        if (pause) {
            ExecutorContext updated = executor.withExecution(executor.getExecution().withState(State.Type.PAUSED), "handlePauseState");

            // propagate the pause to the parent execution when running inside a Loop sub-execution
            if (executor.getExecution().getKind() == ExecutionKind.LOOP) {
                loopExecutionEventQueue.emit(
                    new LoopExecutionEvent(
                        executor.getExecution().getLoopRun(), executor.getExecution().getId(), State.Type.PAUSED, null, null
                    )
                );
            }

            return updated;
        }

        return current == State.Type.PAUSING ? executor.withExecution(executor.getExecution().withState(State.Type.RUNNING), "handlePauseState") : executor;
    }

    private ExecutorContext handleNeverRunnedKilling(ExecutorContext executor) throws InternalException {
        if (executor.getExecution().getTaskRunList() == null || executor.getExecution().getState().getCurrent() != State.Type.KILLING) {
            return executor;
        }

        List<WorkerTaskResult> workerTaskResults = executor.getExecution()
            .getTaskRunList()
            .stream()
            .filter(taskRun -> taskRun.getState().getCurrent().isCreated() || taskRun.getState().getCurrent() == State.Type.RETRYING)
            .map(
                t -> childWorkerTaskTypeToWorkerTask(
                    Optional.of(State.Type.KILLED),
                    t
                )
            )
            .filter(Optional::isPresent)
            .map(Optional::get)
            .toList();

        this.addWorkerTaskResults(executor, workerTaskResults);
        return executor;
    }

    private ExecutorContext handleAfterExecution(ExecutorContext executor) {
        // LOOP sub-executions must not execute afterExecution tasks
        if (!executor.getExecution().getState().isTerminated() || executor.getExecution().getKind() == ExecutionKind.LOOP) {
            return executor;
        }

        // execute afterExecution tasks
        List<ResolvedTask> afterExecutionResolvedTasks = executionService.resolveAfterExecutionTasks(executor.getFlow());
        List<TaskRun> afterExecutionNexts = FlowableUtils.resolveSequentialNexts(executor.getExecution(), afterExecutionResolvedTasks)
            .stream()
            .map(throwFunction(NextTaskRun::getTaskRun))
            .map(taskRun -> taskRun.withForceExecution(true)) // forceExecution so it would be executed even if the execution is killed
            .toList();
        if (!afterExecutionNexts.isEmpty()) {
            return executor.withTaskRun(afterExecutionNexts, "handleAfterExecution ");
        }

        // if nothing more, just return the executor as is
        return executor;
    }

    private ExecutorContext handleEnd(ExecutorContext executor) throws InternalException {
        if (executor.getExecution().getState().isTerminated() || executor.getExecution().getState().isPaused() || executor.getExecution().getState().isRetrying()) {
            return executor;
        }

        List<ResolvedTask> currentTasks = null;
        if (executor.getExecution().getKind() != ExecutionKind.LOOP) {
            currentTasks = executor.getExecution().findTaskDependingFlowState(
                ResolvedTask.of(executor.getFlow().getTasks()),
                ResolvedTask.of(executor.getFlow().getErrors()),
                ResolvedTask.of(executor.getFlow().getFinally())
            );
        } else if (executor.getExecution().getLoopRun() != null) { // should always be true but better be safe
            Loop loop = (Loop) executor.getFlow().findTaskByTaskId(executor.getExecution().getLoopRun().taskId());
            currentTasks = executor.getExecution().findTaskDependingFlowState(
                ResolvedTask.of(loop.getTasks()),
                ResolvedTask.of(loop.getErrors()),
                ResolvedTask.of(loop.getFinally())
            );
        }

        if (currentTasks == null || !executor.getExecution().isTerminated(currentTasks)) {
            return executor;
        }

        return this.onEnd(executor);
    }

    private ExecutorContext handleRestart(ExecutorContext executor) {
        if (executor.getExecution().getState().getCurrent() != State.Type.RESTARTED) {
            return executor;
        }

        metricRegistry
            .counter(MetricRegistry.METRIC_EXECUTOR_EXECUTION_STARTED_COUNT, MetricRegistry.METRIC_EXECUTOR_EXECUTION_STARTED_COUNT_DESCRIPTION, metricRegistry.tags(executor.getExecution()))
            .increment();

        Logs.logExecution(
            executor.getExecution(),
            Level.INFO,
            "Flow restarted"
        );

        return executor.withExecution(executor.getExecution().withState(State.Type.RUNNING), "handleRestart");
    }

    private ExecutorContext handleKilling(ExecutorContext executor) {
        if (executor.getExecution().getState().getCurrent() != State.Type.KILLING) {
            return executor;
        }

        // Only transition to KILLED once all task runs are in a terminal state;
        // flowable parents may still be in KILLING while their children finish.
        if (
            executor.getExecution().getTaskRunList() != null &&
                !executor.getExecution().getTaskRunList().stream().allMatch(t -> t.getState().isTerminated())
        ) {
            return executor;
        }

        Execution newExecution = executor.getExecution().withState(State.Type.KILLED);

        return executor.withExecution(newExecution, "handleKilling");
    }

    private ExecutorContext handleWorkerTasks(final ExecutorContext executor) throws InternalException, QueueException {
        if (executor.getExecution().getTaskRunList() == null || executor.getExecution().getState().getCurrent() == State.Type.KILLING) {
            return executor;
        }

        Optional<TextMapPropagator> textMapPropagator = openTelemetry
            .map(OpenTelemetry::getPropagators)
            .map(ContextPropagators::getTextMapPropagator);

        // submit TaskRun when receiving created, must be done after the state execution store
        Map<Boolean, List<ExecutorContext.ExecutorWorkerTask>> workerTasks = executor.getExecution()
            .getTaskRunList()
            .stream()
            .filter(taskRun -> taskRun.getState().getCurrent().isCreated() && executor.getExecution().getFixtureForTaskRun(taskRun).isEmpty())
            .map(throwFunction(taskRun ->
            {
                Task task = executor.getFlow().findTaskByTaskId(taskRun.getTaskId());
                RunContext runContext = runContextFactory.of(executor.getFlow(), task, executor.getExecution(), taskRun);

                // inject the traceparent into the run context
                textMapPropagator.ifPresent(propagator -> propagator.inject(Context.current(), runContext, RunContextTextMapSetter.INSTANCE));

                WorkerTask workerTask = WorkerTask.builder()
                    .data(WorkerTaskData.from(runContext))
                    .taskRun(taskRun)
                    .task(task)
                    .executionKind(executor.getExecution().getKind())
                    .workingDirectoryId(enclosingWorkingDirectory(taskRun, executor).map(TaskRun::getId).orElse(null))
                    .build();
                if (workerTask.getWorkingDirectoryId() != null && task.getWorkerSelector() != null) {
                    runContext.logger().warn("The workerSelector of task '{}' is ignored: it runs on the worker holding the folder of its WorkingDirectory.", task.getId());
                }
                // Resolve the target Worker Queue for this task
                Optional<WorkerQueueRouting> routing;
                try {
                    routing = resolveWorkerQueue(executor.getFlow(), executor.getExecution(), workerTask, runContext);
                } catch (NoMatchingWorkerQueueException | IllegalVariableEvaluationException e) {
                    runContext.logger()
                        .error(e.getMessage(), workerTask.getTaskRun().getId(), e);
                    // fail the task-run because we cannot determine the target Worker Queue
                    return new ExecutorContext.ExecutorWorkerTask(workerTask.withTaskRun(workerTask.getTaskRun().fail()), runContext);
                }
                if (routing.isEmpty() || routing.get().isDefault()) {
                    return new ExecutorContext.ExecutorWorkerTask(workerTask, runContext);
                }
                WorkerQueueRouting r = routing.get();
                String workerQueueForLog = WorkerQueues.forLog(r.tags(), r.workerQueueId());
                return switch (r.disposition()) {
                    case DISPATCH -> new ExecutorContext.ExecutorWorkerTask(workerTask, runContext);
                    case WAIT_AND_DISPATCH -> {
                        runContext.logger()
                            .info("No workers are available for {}, waiting for one to be available.", workerQueueForLog);
                        yield new ExecutorContext.ExecutorWorkerTask(workerTask, runContext);
                    }
                    case FAIL -> {
                        runContext.logger()
                            .error("No workers are available for {}, failing the task.", workerQueueForLog);
                        yield new ExecutorContext.ExecutorWorkerTask(workerTask.withTaskRun(workerTask.getTaskRun().fail()), runContext);
                    }
                    case CANCEL -> {
                        runContext.logger()
                            .info("No workers are available for {}, canceling the task.", workerQueueForLog);
                        yield new ExecutorContext.ExecutorWorkerTask(workerTask.withTaskRun(workerTask.getTaskRun().withState(State.Type.CANCELLED)), runContext);
                    }
                };
            })
            )
            .collect(
                Collectors.groupingBy(
                    executorTask -> executorTask.workerTask().getTaskRun().getState().isFailed() || executorTask.workerTask().getTaskRun().getState().getCurrent() == State.Type.CANCELLED
                )
            );

        // mock WorkerTaskResult for mocked execution
        // submit TaskRun when receiving created, must be done after the state execution store
        boolean hasMockedWorkerTask = false;
        record FixtureAndTaskRun(TaskFixture fixture, TaskRun taskRun) {
        }
        if (executor.getExecution().getFixtures() != null) {
            RunContext runContext = runContextInitializer.forExecutor(
                (DefaultRunContext) runContextFactory.of(
                    executor.getFlow(),
                    executor.getExecution()
                )
            );
            List<WorkerTaskResult> workerTaskResults = executor.getExecution()
                .getTaskRunList()
                .stream()
                .filter(taskRun -> taskRun.getState().getCurrent().isCreated())
                .flatMap(taskRun -> executor.getExecution().getFixtureForTaskRun(taskRun).stream().map(fixture -> new FixtureAndTaskRun(fixture, taskRun)))
                .map(throwFunction(fixtureAndTaskRun ->
                {
                    return WorkerTaskResult.builder()
                        .taskRun(fixtureAndTaskRun.taskRun().withState(Optional.ofNullable(fixtureAndTaskRun.fixture().getState()).orElse(State.Type.SUCCESS)))
                        .outputs(fixtureAndTaskRun.fixture().getOutputs() == null ? null : runContext.render(fixtureAndTaskRun.fixture().getOutputs()))
                        .build();
                }
                ))
                .toList();

            hasMockedWorkerTask = !workerTaskResults.isEmpty();
            this.addWorkerTaskResults(executor, workerTaskResults);
        }

        if (workerTasks.isEmpty() || hasMockedWorkerTask) {
            return executor;
        }

        ExecutorContext executorToReturn = executor;

        // suspend on breakpoint: if a breakpoint is for a CREATED taskrun, set the execution state to BREAKPOINT and ends here
        if (!ListUtils.isEmpty(executor.getExecution().getBreakpoints())) {
            List<Breakpoint> breakpoints = executor.getExecution().getBreakpoints();
            if (
                executor.getExecution()
                    .getTaskRunList()
                    .stream()
                    .anyMatch(taskRun -> shouldSuspend(taskRun, breakpoints))
            ) {
                List<TaskRun> newTaskRuns = executor.getExecution().getTaskRunList().stream().map(
                    taskRun ->
                    {
                        if (shouldSuspend(taskRun, breakpoints)) {
                            return taskRun.withState(State.Type.BREAKPOINT);
                        }
                        return taskRun;
                    }
                ).toList();
                Execution newExecution = executor.getExecution().withTaskRunList(newTaskRuns).withState(State.Type.BREAKPOINT);
                executorToReturn = executorToReturn.withExecution(newExecution, "handleBreakpoint");
                Logs.logExecution(
                    newExecution,
                    Level.INFO,
                    "Flow is suspended at a breakpoint."
                );

                if (newExecution.getKind() == ExecutionKind.LOOP) {
                    loopExecutionEventQueue.emit(
                        new LoopExecutionEvent(newExecution.getLoopRun(), newExecution.getId(), State.Type.BREAKPOINT, null, null)
                    );
                }
            }
        }

        // Ends FAILED or CANCELLED task runs by creating worker task results
        List<ExecutorContext.ExecutorWorkerTask> endedTasks = workerTasks.get(true);
        if (endedTasks != null && !endedTasks.isEmpty()) {
            List<WorkerTaskResult> failed = endedTasks
                .stream()
                .map(executorTask -> WorkerTaskResult.builder().taskRun(executorTask.workerTask().getTaskRun()).build())
                .toList();

            this.addWorkerTaskResults(executor, failed);
        }

        // Send other TaskRun to the worker (create worker tasks)
        List<ExecutorContext.ExecutorWorkerTask> processingTasks = workerTasks.get(false);
        if (processingTasks != null && !processingTasks.isEmpty() && !executor.getExecution().getState().isBreakpoint()) {
            executorToReturn = executorToReturn.withWorkerTasks(processingTasks, "handleWorkerTasks");

            metricRegistry
                .counter(MetricRegistry.METRIC_EXECUTOR_TASKRUN_CREATED_COUNT, MetricRegistry.METRIC_EXECUTOR_TASKRUN_CREATED_COUNT_DESCRIPTION, metricRegistry.tags(executor.getExecution()))
                .increment(processingTasks.size());
        }

        return executorToReturn;
    }

    private boolean shouldSuspend(TaskRun taskRun, List<Breakpoint> breakpoints) {
        return taskRun.getState().getCurrent().isCreated()
            && !taskRun.getState().isResumingFromBreakpoint()
            && breakpoints.stream()
                .anyMatch(
                    breakpoint -> taskRun.getTaskId().equals(breakpoint.getId())
                        && (breakpoint.getValue() == null || Objects.equals(taskRun.getValue(), breakpoint.getValue()))
                );
    }

    private ExecutorContext handleExecutableTasks(final ExecutorContext executor) {
        List<SubflowExecution<?>> executions = new ArrayList<>();
        List<SubflowExecutionResult> subflowExecutionResults = new ArrayList<>();

        boolean haveFlows = executor.getWorkerTasks()
            .removeIf(executorTask ->
            {
                WorkerTask workerTask = executorTask.workerTask();
                if (!(workerTask.getTask() instanceof ExecutableTask)) {
                    return false;
                }

                var executableTask = (Task & ExecutableTask<?>) workerTask.getTask();
                try {
                    // mark taskrun as running to avoid multiple try for failed
                    TaskRun executableTaskRun = executor.getExecution()
                        .findTaskRunByTaskRunId(workerTask.getTaskRun().getId());
                    executor.withExecution(
                        executor
                            .getExecution()
                            .withTaskRun(executableTaskRun.withState(State.Type.RUNNING)),
                        "handleExecutableTaskRunning"
                    );

                    // handle runIf
                    if (!TruthUtils.isTruthy(executorTask.runContext().render(workerTask.getTask().getRunIf()))) {
                        executor.withExecution(
                            executor
                                .getExecution()
                                .withTaskRun(executableTaskRun.withState(State.Type.SKIPPED).addAttempt(TaskRunAttempt.builder().state(new State().withState(State.Type.SKIPPED)).build())),
                            "handleExecutableTaskSkipped"
                        );
                        return false;
                    }

                    RunContext runContext = executorTask.runContext();
                    List<SubflowExecution<?>> subflowExecutions = executableTask
                        .createSubflowExecutions(runContext, flowExecutorInterface, executor.getFlow(), executor.getExecution(), executableTaskRun);
                    if (subflowExecutions.isEmpty()) {
                        // if no executions we move the task to SUCCESS immediately
                        executor.withExecution(
                            executor
                                .getExecution()
                                .withTaskRun(executableTaskRun.withState(State.Type.SUCCESS)),
                            "handleExecutableTaskRunnings.noExecution"
                        );
                    } else {
                        executions.addAll(subflowExecutions);
                        Optional<FlowInterface> flow = flowExecutorInterface.findByExecution(subflowExecutions.getFirst().getExecution());
                        if (flow.isPresent()) {
                            // add SubflowExecutionResults to notify parents
                            for (SubflowExecution<?> subflowExecution : subflowExecutions) {
                                Optional<SubflowExecutionResult> subflowExecutionResult = executableTask.createSubflowExecutionResult(
                                    runContext,
                                    // if we didn't wait for the execution, we directly set the state to SUCCESS
                                    executableTask.waitForExecution() ? subflowExecution.getParentTaskRun() : subflowExecution.getParentTaskRun().withState(State.Type.SUCCESS),
                                    flow.get(),
                                    subflowExecution.getExecution(),
                                    subflowExecution.getOutputs()
                                );
                                subflowExecutionResult.ifPresent(subflowExecutionResults::add);
                            }
                        } else {
                            log.error("Unable to find flow for execution {}", subflowExecutions.getFirst().getExecution().getId());
                        }
                    }
                } catch (Exception e) {
                    try {
                        executor
                            .withExecution(executor.getExecution().withTaskRun(workerTask.getTaskRun().fail()), "handleExecutableTasks")
                            .withException(e, "handleExecutableTasks");
                    } catch (InternalException ex) {
                        log.error("Unable to fail the executable task.", ex);
                    }
                }
                return true;
            });

        if (!haveFlows) {
            return executor;
        }

        ExecutorContext resultExecutor = executor.withSubflowExecutions(executions, "handleExecutableTasks");

        if (!subflowExecutionResults.isEmpty()) {
            resultExecutor = executor.withSubflowExecutionResults(subflowExecutionResults, "handleExecutableTaskWorkerTaskResults");
        }

        return resultExecutor;
    }

    private ExecutorContext handleExecutionUpdatingTasks(final ExecutorContext executor) throws InternalException {
        List<WorkerTaskResult> workerTaskResults = new ArrayList<>();

        executor.getWorkerTasks()
            .removeIf(executorTask ->
            {
                WorkerTask workerTask = executorTask.workerTask();
                if (!(workerTask.getTask() instanceof ExecutionUpdatableTask executionUpdatingTask)) {
                    return false;
                }

                try {
                    // Skip task if runIf condition is false
                    if (!TruthUtils.isTruthy(executorTask.runContext().render(workerTask.getTask().getRunIf()))) {
                        executor.withExecution(
                            executor
                                .getExecution()
                                .withTaskRun(
                                    workerTask.getTaskRun().withState(State.Type.SKIPPED).addAttempt(TaskRunAttempt.builder().state(new State().withState(State.Type.SKIPPED)).build())
                                ),
                            "handleExecutionUpdatingTaskSkipped"
                        );
                        return false;
                    }

                    TaskRun runningTaskRun = workerTask.getTaskRun().run();

                    var newExecution = executionUpdatingTask.update(executor.getExecution(), executorTask.runContext());
                    if (newExecution.getState().getCurrent() == State.Type.KILLED) {
                        killQueue.emit(
                            ExecutionKilledExecution.builder()
                                .state(ExecutionKilled.State.REQUESTED)
                                .executionId(newExecution.getId())
                                .isOnKillCascade(true)
                                .tenantId(newExecution.getTenantId())
                                .build()
                        );
                    }
                    executor.withExecution(
                        newExecution.withTaskRun(runningTaskRun),
                        "handleExecutionUpdatingTasks.updateExecution"
                    );

                    var terminalState = executionUpdatingTask
                        .resolveState(executorTask.runContext(), executor.getExecution())
                        .orElse(State.Type.SUCCESS);

                    TaskRunAttempt terminalAttempt = runningTaskRun.lastAttempt().withState(terminalState);

                    workerTaskResults.add(
                        WorkerTaskResult.builder()
                            .taskRun(
                                runningTaskRun
                                    .withAttempts(List.of(terminalAttempt))
                                    .withState(terminalState)
                            )
                            .build()
                    );
                } catch (Exception e) {
                    Task task = workerTask.getTask();
                    // Log against the task run so the failure carries its taskId/taskRunId, not only the execution.
                    executorTask.runContext().logger().error("Failed to process task: {}", e.getMessage(), e);

                    // State.Type.fail resolves the failure against allowFailure/allowWarning: FAILED, WARNING or SUCCESS.
                    State.Type failState = State.Type.fail(task);
                    // Fail the execution only when the task itself ends FAILED; WARNING/SUCCESS let it continue.
                    if (failState == State.Type.FAILED) {
                        executor.withException(e, "handleExecutionUpdatingTasks");
                    }

                    TaskRunAttempt failedAttempt = TaskRunAttempt.builder().state(new State(failState)).build();
                    workerTaskResults.add(
                        WorkerTaskResult.builder()
                            .taskRun(workerTask.getTaskRun().withAttempts(List.of(failedAttempt)).withState(failState))
                            .build()
                    );
                }
                return true;
            });

        this.addWorkerTaskResults(executor, workerTaskResults);

        return executor;
    }

    public void addWorkerTaskResults(ExecutorContext executor, List<WorkerTaskResult> workerTaskResults) throws InternalException {
        for (WorkerTaskResult workerTaskResult : workerTaskResults) {
            this.addWorkerTaskResult(executor, () -> executor.getFlow(), workerTaskResult);
        }
    }

    public void addWorkerTaskResult(ExecutorContext executor, Supplier<FlowWithSource> flow, WorkerTaskResult workerTaskResult) throws InternalException {
        TaskRun taskRun = workerTaskResult.getTaskRun();
        if (taskRun.getParentTaskRunId() != null && executor.getExecution().findTaskRunByTaskRunIdIfPresent(taskRun.getId()).isEmpty()) {
            // a task of a WorkingDirectory that ran again after losing its worker
            log.debug("Ignoring the result of task run '{}' which is no longer part of execution '{}'", taskRun.getId(), taskRun.getExecutionId());
            return;
        }

        // add dynamic taskruns
        this.addAdditionalTaskRun(
            executor,
            workerTaskResult
        );

        Execution newExecution = executor.getExecution().withTaskRun(taskRun);
        // If the worker task result is killed, we must check if it has a parents to also kill them if not already done.
        // Running flowable tasks that have child tasks running in the worker will be killed thanks to that.
        if (taskRun.getState().getCurrent() == State.Type.KILLED && taskRun.getParentTaskRunId() != null) {
            newExecution = executionService.killParentTaskruns(taskRun, newExecution);
        }
        executor.withExecution(newExecution, "addWorkerTaskResult");

        if (taskRun.getState().isTerminated()) {
            log.trace("TaskRun terminated: {}", taskRun);

            try {
                // outputs
                taskOutputService.saveOutputs(taskRun, workerTaskResult.getOutputs());
            } finally {
                metricRegistry
                    .counter(
                        MetricRegistry.METRIC_EXECUTOR_TASKRUN_ENDED_COUNT,
                        MetricRegistry.METRIC_EXECUTOR_TASKRUN_ENDED_COUNT_DESCRIPTION,
                        metricRegistry.tags(workerTaskResult)
                    )
                    .increment();

                metricRegistry
                    .timer(
                        MetricRegistry.METRIC_EXECUTOR_TASKRUN_ENDED_DURATION,
                        MetricRegistry.METRIC_EXECUTOR_TASKRUN_ENDED_DURATION_DESCRIPTION,
                        metricRegistry.tags(workerTaskResult)
                    )
                    .record(taskRun.getState().getDurationOrComputeIt());
            }
        }
    }

    private void addAdditionalTaskRun(ExecutorContext executor, WorkerTaskResult workerTaskResult) {
        Execution execution = executor.getExecution();
        List<TaskRun> taskRuns = new ArrayList<>(ListUtils.emptyOnNull(execution.getTaskRunList()));

        // declared dynamic tasks
        if (!ListUtils.isEmpty(workerTaskResult.getDynamicTaskRuns())) {
            taskRuns.addAll(workerTaskResult.getDynamicTaskRuns());
        }

        if (taskRuns.size() > ListUtils.emptyOnNull(execution.getTaskRunList()).size()) {
            executor.withExecution(execution.withTaskRunList(taskRuns), "addAdditionalTaskRun");
        }
    }

    public void log(Logger log, boolean in, WorkerJob value) {
        if (log.isDebugEnabled()) { // taskRun().toStringState() is costly so we avoid calling it if not needed
            if (value instanceof WorkerTask workerTask) {
                log.debug(
                    "{} {} : {}",
                    in ? "<< IN " : ">> OUT",
                    workerTask.getClass().getSimpleName(),
                    workerTask.getTaskRun().toStringState()
                );
            } else if (value instanceof WorkerTrigger workerTrigger) {
                log.debug(
                    "{} {} : {}",
                    in ? "<< IN " : ">> OUT",
                    workerTrigger.getClass().getSimpleName(),
                    workerTrigger.uid()
                );
            }
        }
    }

    public void log(Logger log, boolean in, WorkerTaskResult value) {
        if (log.isDebugEnabled()) { // taskRun().toStringState() is costly so we avoid calling it if not needed
            log.debug(
                "{} {} : {}",
                in ? "<< IN " : ">> OUT",
                value.getClass().getSimpleName(),
                value.getTaskRun().toStringState()
            );
        }
    }

    public void log(Logger log, boolean in, SubflowExecutionResult value) {
        if (log.isDebugEnabled()) { // taskRun().toStringState() is costly so we avoid calling it if not needed
            log.debug(
                "{} {} : {}",
                in ? "<< IN " : ">> OUT",
                value.getClass().getSimpleName(),
                value.getParentTaskRun().toStringState()
            );
        }
    }

    public void log(Logger log, boolean in, SubflowExecutionEnd value) {
        if (log.isDebugEnabled()) { // taskRun().toStringState() is costly so we avoid calling it if not needed
            log.debug(
                "{} {} : {}",
                in ? "<< IN " : ">> OUT",
                value.getClass().getSimpleName(),
                value.toStringState()
            );
        }
    }

    public void log(Logger log, boolean in, Execution value) {
        if (log.isDebugEnabled()) { // taskRun().toStringState() is costly so we avoid calling it if not needed
            log.debug(
                "{} {} [key='{}']\n{}",
                in ? "<< IN " : ">> OUT",
                value.getClass().getSimpleName(),
                value.getId(),
                value.toStringState()
            );
        }
    }

    public void log(Logger log, boolean in, ExecutorContext value) {
        if (log.isDebugEnabled()) { // taskRun().toStringState() is costly so we avoid calling it if not needed
            log.debug(
                "{} {} [key='{}', from='{}', crc32='{}']\n{}",
                in ? "<< IN " : ">> OUT",
                value.getClass().getSimpleName(),
                value.getExecution().getId(),
                value.getFrom(),
                value.getExecution().toCrc32State(),
                value.getExecution().toStringState()
            );
        }
    }

    public void log(Logger log, boolean in, LoopExecutionEvent value) {
        if (log.isDebugEnabled()) {
            log.debug(
                "{} {} : {}",
                in ? "<< IN " : ">> OUT",
                value.getClass().getSimpleName(),
                value.toStringState()
            );
        }
    }

    public void log(Logger log, Boolean in, ExecutionKilledExecution value) {
        log.debug(
            "{} {} [key='{}']\n{}",
            in ? "<< IN " : ">> OUT",
            value.getClass().getSimpleName(),
            value.getExecutionId(),
            value
        );
    }

    /**
     * Handle flow ExecutionChangedSLA on an executor.
     * If there are SLA violations, it will take care of updating the execution based on the SLA behavior.
     * NOTE: Loop executions are skipped.
     *
     * @see #processViolation(RunContext, ExecutorContext, Violation)
     *      <p>
     *      WARNING: ATM, only the first violation will update the execution.
     */
    public ExecutorContext handleExecutionChangedSLA(ExecutorContext executor) throws QueueException {
        if (
            executor.getFlow() == null || ListUtils.isEmpty(executor.getFlow().getSla()) || executor.getExecution().getState().isTerminated() ||
                executor.getExecution().getKind() == ExecutionKind.LOOP
        ) {
            return executor;
        }

        RunContext runContext = runContextFactory.of(executor.getFlow(), executor.getExecution());
        List<Violation> violations = slaService.evaluateExecutionChangedSLA(runContext, executor.getFlow(), executor.getExecution());
        if (!violations.isEmpty()) {
            metricRegistry
                .counter(MetricRegistry.METRIC_EXECUTOR_SLA_VIOLATION_COUNT, MetricRegistry.METRIC_EXECUTOR_SLA_VIOLATION_COUNT_DESCRIPTION, metricRegistry.tags(executor.getExecution()))
                .increment(violations.size());

            // For now, we only consider the first violation to be capable of updating the execution.
            // Other violations would only be logged.
            Violation violation = violations.getFirst();
            return processViolation(runContext, executor, violation);
        }

        return executor;
    }

    /**
     * Process an SLA violation on an executor:
     * - If behavior is FAIL or CANCEL: kill the execution, then return it with the new state.
     * - If behavior is NONE: do nothing and return an unmodified executor.
     * <p>
     * Then, if there are labels, they are added to the SLA (modifying the executor)
     */
    public ExecutorContext processViolation(RunContext runContext, ExecutorContext executor, Violation violation) throws QueueException {
        boolean hasChanged = false;
        Execution newExecution = switch (violation.behavior()) {
            case FAIL -> {
                runContext.logger().error("Execution failed due to SLA '{}' violated: {}", violation.slaId(), violation.reason());
                hasChanged = true;
                yield markAs(executor.getExecution(), State.Type.FAILED);
            }
            case CANCEL -> {
                hasChanged = true;
                yield markAs(executor.getExecution(), State.Type.CANCELLED);
            }
            case NONE -> executor.getExecution();
        };

        if (!ListUtils.isEmpty(violation.labels()) && !LabelService.containsAll(executor.getExecution().getLabels(), violation.labels())) {
            List<Label> labels = new ArrayList<>(newExecution.getLabels());
            labels.addAll(violation.labels());
            hasChanged = true;
            newExecution = newExecution.withLabels(labels);
        }

        if (hasChanged) {
            return executor.withExecution(newExecution, "SLAViolation");
        }
        return executor;
    }

    private Execution markAs(Execution execution, State.Type state) throws QueueException {
        Execution newExecution = execution.findLastNotTerminated()
            .map(taskRun ->
            {
                try {
                    return execution.withTaskRun(taskRun.withStateAndAttempt(state));
                } catch (InternalException e) {
                    // in case we cannot update the last not terminated task run, we ignore it
                    return execution;
                }
            })
            .orElse(execution)
            .withState(state);

        killQueue.emit(
            ExecutionKilledExecution
                .builder()
                .state(ExecutionKilled.State.REQUESTED)
                .executionState(state)
                .executionId(execution.getId())
                .isOnKillCascade(true)
                .tenantId(execution.getTenantId())
                .build()
        );

        return newExecution;
    }
}
