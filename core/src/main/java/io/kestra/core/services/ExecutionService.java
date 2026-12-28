package io.kestra.core.services;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.reactivestreams.Publisher;
import org.slf4j.event.Level;

import io.kestra.core.async.AsyncOperationsConfiguration;
import io.kestra.core.debug.Breakpoint;
import io.kestra.core.events.CrudEvent;
import io.kestra.core.events.ExecutionResumedEvent;
import io.kestra.core.exceptions.ConflictException;
import io.kestra.core.exceptions.FlowProcessingException;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.exceptions.InternalException;
import io.kestra.core.exceptions.KestraRuntimeException;
import io.kestra.core.executor.command.Create;
import io.kestra.core.executor.command.ExecutionCommand;
import io.kestra.core.executor.command.ResumeFromBreakpoint;
import io.kestra.core.models.Label;
import io.kestra.core.models.executions.*;
import io.kestra.core.models.executions.statistics.TaskRunStatistic;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.FlowInterface;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.Input;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.flows.input.InputAndValue;
import io.kestra.core.models.hierarchies.AbstractGraphTask;
import io.kestra.core.models.hierarchies.GraphCluster;
import io.kestra.core.models.tasks.ExecutableTask;
import io.kestra.core.models.tasks.FlowableTask;
import io.kestra.core.models.tasks.ResolvedTask;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.tasks.retrys.AbstractRetry;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.repositories.CheckpointRepositoryInterface;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.repositories.LogDataStoreInterface;
import io.kestra.core.repositories.MetricRepositoryInterface;
import io.kestra.core.runners.ApprovalRequestHandler;
import io.kestra.core.runners.ExecutableUtils;
import io.kestra.core.runners.FlowInputOutput;
import io.kestra.core.runners.LogEntryEmitter;
import io.kestra.core.runners.ProcessedFlow;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.scheduler.events.TriggerExecutionDeleted;
import io.kestra.core.scheduler.queue.TriggerEventQueue;
import io.kestra.core.searchable.SearchableData;
import io.kestra.core.searchable.SearchableDataRepositoryInterface;
import io.kestra.core.storages.StorageContext;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.trace.propagation.TracePropagation;
import io.kestra.core.utils.Await;
import io.kestra.core.utils.GraphUtils;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.Logs;
import io.kestra.core.utils.MapUtils;
import io.kestra.plugin.core.flow.Approval;
import io.kestra.plugin.core.flow.Loop;
import io.kestra.plugin.core.flow.LoopUntil;
import io.kestra.plugin.core.flow.PausableTask;
import io.kestra.plugin.core.flow.Pause;
import io.kestra.plugin.core.flow.StatefulTask;
import io.kestra.plugin.core.flow.WorkingDirectory;

import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.data.model.Pageable;
import io.micronaut.http.multipart.CompletedPart;
import io.opentelemetry.api.OpenTelemetry;
import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Getter;
import lombok.experimental.SuperBuilder;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import static io.kestra.core.utils.Rethrow.*;

/**
 * Whether an action is allowed on an execution of a deleted or disabled flow is described on {@link Execution}.
 */
@Singleton
@Slf4j
public class ExecutionService {
    public static final int APPROVAL_COMMENT_MAX_LENGTH = 4096;

    public static final String APPROVAL_RESUME_REFUSED = "Execution '%s' is paused on an Approval task, which can only be decided through the review action.";

    private final StorageInterface storageInterface;
    private final ExecutionRepositoryInterface executionRepository;
    private final LogDataStoreInterface logRepository;
    private final MetricRepositoryInterface metricRepository;
    private final FlowInputOutput flowInputOutput;
    private final ApplicationEventPublisher<CrudEvent<Execution>> eventPublisher;
    private final ConcurrencyLimitService concurrencyLimitService;
    private final FlowParsingService flowParsingService;
    private final TaskOutputService taskOutputService;
    private final RunContextFactory runContextFactory;
    private final ApprovalRequestHandler approvalRequestHandler;
    private final ExecutionOutputService executionOutputService;
    private final SearchableDataRepositoryInterface searchableDataRepository;
    private final CheckpointRepositoryInterface checkpointRepository;
    private final DispatchQueueInterface<ExecutionCommand> executionCommandQueue;
    private final BroadcastQueueInterface<ExecutionKilled> killQueue;
    private final DispatchQueueInterface<LoopExecutionEvent> loopExecutionEventQueue;
    private final AsyncOperationWaiter asyncOperationWaiter;
    private final AsyncOperationsConfiguration asyncOperationsConfiguration;
    private final TriggerEventQueue triggerEventQueue;
    private final LogEntryEmitter logEntryEmitter;
    private final Optional<OpenTelemetry> openTelemetry;
    private final List<ExecutionDataPurger> executionDataPurgers;

    @Inject
    public ExecutionService(
        StorageInterface storageInterface,
        ExecutionRepositoryInterface executionRepository,
        LogDataStoreInterface logRepository,
        MetricRepositoryInterface metricRepository,
        FlowInputOutput flowInputOutput,
        ApplicationEventPublisher<CrudEvent<Execution>> eventPublisher,
        ConcurrencyLimitService concurrencyLimitService,
        FlowParsingService flowParsingService,
        TaskOutputService taskOutputService,
        RunContextFactory runContextFactory,
        ApprovalRequestHandler approvalRequestHandler,
        ExecutionOutputService executionOutputService,
        SearchableDataRepositoryInterface searchableDataRepository,
        CheckpointRepositoryInterface checkpointRepository,
        DispatchQueueInterface<ExecutionCommand> executionCommandQueue,
        BroadcastQueueInterface<ExecutionKilled> killQueue,
        DispatchQueueInterface<LoopExecutionEvent> loopExecutionEventQueue,
        AsyncOperationWaiter asyncOperationWaiter,
        AsyncOperationsConfiguration asyncOperationsConfiguration,
        TriggerEventQueue triggerEventQueue,
        LogEntryEmitter logEntryEmitter,
        Optional<OpenTelemetry> openTelemetry,
        List<ExecutionDataPurger> executionDataPurgers) {
        this.storageInterface = Objects.requireNonNull(storageInterface);
        this.executionRepository = Objects.requireNonNull(executionRepository);
        this.logRepository = Objects.requireNonNull(logRepository);
        this.metricRepository = Objects.requireNonNull(metricRepository);
        this.flowInputOutput = Objects.requireNonNull(flowInputOutput);
        this.eventPublisher = Objects.requireNonNull(eventPublisher);
        this.concurrencyLimitService = Objects.requireNonNull(concurrencyLimitService);
        this.flowParsingService = Objects.requireNonNull(flowParsingService);
        this.taskOutputService = Objects.requireNonNull(taskOutputService);
        this.runContextFactory = Objects.requireNonNull(runContextFactory);
        this.approvalRequestHandler = Objects.requireNonNull(approvalRequestHandler);
        this.executionOutputService = Objects.requireNonNull(executionOutputService);
        this.searchableDataRepository = Objects.requireNonNull(searchableDataRepository);
        this.checkpointRepository = Objects.requireNonNull(checkpointRepository);
        this.executionCommandQueue = Objects.requireNonNull(executionCommandQueue);
        this.killQueue = Objects.requireNonNull(killQueue);
        this.loopExecutionEventQueue = Objects.requireNonNull(loopExecutionEventQueue);
        this.asyncOperationWaiter = Objects.requireNonNull(asyncOperationWaiter);
        this.asyncOperationsConfiguration = Objects.requireNonNull(asyncOperationsConfiguration);
        this.triggerEventQueue = Objects.requireNonNull(triggerEventQueue);
        this.logEntryEmitter = Objects.requireNonNull(logEntryEmitter);
        this.openTelemetry = Objects.requireNonNull(openTelemetry);
        this.executionDataPurgers = Objects.requireNonNull(executionDataPurgers);
    }

    public Execution getExecutionIfPause(final String tenant, final @NotNull String executionId, boolean withACL) {
        Execution execution = getExecution(tenant, executionId, withACL);

        if (!execution.getState().isPaused()) {
            throw new ConflictException("Cannot resume execution '%s': it is not paused.".formatted(executionId));
        }

        return execution;
    }

    public Execution getExecution(final String tenant, final @NotNull String executionId, boolean withACL) {
        Optional<Execution> maybeExecution = withACL ? executionRepository.findById(tenant, executionId) : executionRepository.findByIdWithoutAcl(tenant, executionId);

        return maybeExecution
            .orElseThrow(() -> new NoSuchElementException("Execution '" + executionId + "' not found."));
    }

    /**
     * Retry set the given taskRun in the created state
     * and return the execution in the running state
     **/
    public Execution retryTask(Execution execution, Flow flow, String taskRunId) throws InternalException {
        TaskRun taskRun = execution.findTaskRunByTaskRunId(taskRunId).withState(State.Type.CREATED);
        List<TaskRun> taskRunList = new ArrayList<>(execution.getTaskRunList());

        if (flow.findTaskByTaskId(taskRun.getTaskId()) instanceof WorkingDirectory) {
            // a retried WorkingDirectory runs all its children again, under new task runs
            Set<String> descendantIds = execution.findAllChildren(taskRun).stream().map(TaskRun::getId).collect(Collectors.toSet());
            taskRunList.removeIf(child -> descendantIds.contains(child.getId()));
        }

        if (taskRun.getParentTaskRunId() != null) {
            // we need to find the parent to remove any errors or finally tasks already executed
            // When the task run belongs to a Loop sub-execution its logical
            // parent (the Loop task run) lives in the parent execution, not this one.
            Optional<TaskRun> maybeParentTaskRun = ListUtils.emptyOnNull(execution.getTaskRunList()).stream()
                .filter(t -> t.getId().equals(taskRun.getParentTaskRunId()))
                .findFirst();
            if (maybeParentTaskRun.isPresent()) {
                TaskRun parentTaskRun = maybeParentTaskRun.get();
                Task parentTask = flow.findTaskByTaskId(parentTaskRun.getTaskId());
                // a retried errors or finally task keeps the task runs of its own block, as it is one of them
                if (parentTask instanceof FlowableTask<?> flowableTask
                    && !isErrorsOrFinallyTask(flowableTask, taskRun)
                    && !(parentTask instanceof Pause pause && pause.isOnPause(taskRun))) {
                    if (flowableTask.getErrors() != null) {
                        List<Task> allErrors = Stream.concat(
                            flowableTask.getErrors().stream()
                                .filter(task -> task.isFlowable() && ((FlowableTask<?>) task).getErrors() != null)
                                .flatMap(task -> ((FlowableTask<?>) task).getErrors().stream()),
                            flowableTask.getErrors().stream()
                        )
                            .toList();
                        allErrors.forEach(error -> taskRunList.removeIf(t -> t.getTaskId().equals(error.getId())));
                    }

                    if (flowableTask.getFinally() != null) {
                        List<Task> allFinally = Stream.concat(
                            flowableTask.getFinally().stream()
                                .filter(task -> task.isFlowable() && ((FlowableTask<?>) task).getFinally() != null)
                                .flatMap(task -> ((FlowableTask<?>) task).getFinally().stream()),
                            flowableTask.getFinally().stream()
                        )
                            .toList();
                        allFinally.forEach(error -> taskRunList.removeIf(t -> t.getTaskId().equals(error.getId())));
                    }
                }
            }

            return execution.withTaskRunList(taskRunList).withTaskRun(taskRun).withState(State.Type.RUNNING);
        }

        return execution.withTaskRunList(taskRunList).withTaskRun(taskRun).withState(State.Type.RUNNING);
    }

    private static boolean isErrorsOrFinallyTask(FlowableTask<?> flowableTask, TaskRun taskRun) {
        return Stream.concat(ListUtils.emptyOnNull(flowableTask.getErrors()).stream(), ListUtils.emptyOnNull(flowableTask.getFinally()).stream())
            .anyMatch(task -> task.getId().equals(taskRun.getTaskId()));
    }

    /**
     * Removes all the task runs of a WorkingDirectory whose worker was lost with its folder, so that it runs again from
     * its {@link io.kestra.plugin.core.flow.WorkingDirectory.Open}, and kills the subflow and loop sub-executions still
     * running for the removed task runs.
     *
     * @return the updated execution, or empty when the execution, the WorkingDirectory or the lost task run already
     *         ended, or when the lost task run is no longer part of the execution, as the WorkingDirectory already ran again
     */
    public Optional<Execution> restartWorkingDirectory(Execution execution, Flow flow, String workingDirectoryTaskRunId, String lostTaskRunId) throws QueueException {
        Optional<TaskRun> workingDirectory = execution.findTaskRunByTaskRunIdIfPresent(workingDirectoryTaskRunId);
        Optional<TaskRun> lostTaskRun = execution.findTaskRunByTaskRunIdIfPresent(lostTaskRunId);
        if (
            execution.getState().isTerminated() || workingDirectory.isEmpty() || workingDirectory.get().getState().isTerminated()
                || lostTaskRun.isEmpty() || lostTaskRun.get().getState().isTerminated()
        ) {
            return Optional.empty();
        }

        Set<String> descendantIds = new HashSet<>(Set.of(workingDirectoryTaskRunId));
        List<TaskRun> taskRuns = new ArrayList<>(execution.getTaskRunList());
        boolean found;
        do {
            found = taskRuns.removeIf(child -> child.getParentTaskRunId() != null && descendantIds.contains(child.getParentTaskRunId()) && descendantIds.add(child.getId()));
        } while (found);
        Logs.logTaskRun(workingDirectory.get(), Level.WARN, "The worker of the WorkingDirectory was lost with its folder, all its tasks run again.");
        killChildExecutions(execution, flow, descendantIds);
        return Optional.of(execution.withTaskRunList(taskRuns));
    }

    private void killChildExecutions(Execution execution, Flow flow, Set<String> taskRunIds) throws QueueException {
        Set<String> runningTaskRunIds = execution.getTaskRunList().stream()
            .filter(taskRun -> taskRunIds.contains(taskRun.getId()) && !taskRun.getState().isTerminated())
            .filter(taskRun ->
            {
                Task task = flow.findTaskByTaskIdOrNull(taskRun.getTaskId());
                return task instanceof ExecutableTask<?> || task instanceof Loop;
            })
            .map(TaskRun::getId)
            .collect(Collectors.toSet());
        if (runningTaskRunIds.isEmpty()) {
            return;
        }

        Stream<Execution> subflowExecutions = executionRepository.findAllByTriggerExecutionId(execution.getTenantId(), execution.getId())
            .filter(ExecutableUtils::isSubflow)
            .filter(child -> runningTaskRunIds.contains(child.getTrigger().getVariables().get("taskRunId")))
            .toStream();
        Stream<Execution> loopSubExecutions = executionRepository.findLoopSubExecutions(execution.getTenantId(), execution.getId(), null).stream()
            .filter(child -> child.getLoopRun() != null && runningTaskRunIds.contains(child.getLoopRun().taskRunId()));
        for (Execution child : Stream.concat(subflowExecutions, loopSubExecutions).filter(child -> !child.getState().isTerminated()).toList()) {
            killQueue.emit(
                ExecutionKilledExecution.builder()
                    .executionId(child.getId())
                    .isOnKillCascade(true)
                    .state(ExecutionKilled.State.REQUESTED)
                    .tenantId(child.getTenantId())
                    .build()
            );
        }
    }

    public Execution retryWaitFor(Execution execution, String flowableTaskRunId) {
        if (execution.getTaskRunList() == null) {
            return execution.withState(State.Type.RUNNING);
        }

        // Pre-build an id→TaskRun map, so ancestor-chain walks are O(1) per step.
        Map<String, TaskRun> byId = execution.getTaskRunList().stream()
            .collect(Collectors.toMap(TaskRun::getId, t -> t));

        // Remove all descendants (not just direct children) of the iterating LoopUntil so that nested
        // LoopUntil tasks start the next iteration with a clean state and don't inherit stale outputs.
        List<TaskRun> discarded = new ArrayList<>();
        List<TaskRun> newTaskRuns = execution
            .getTaskRunList()
            .stream()
            .map(taskRun ->
            {
                if (taskRun.getId().equals(flowableTaskRunId)) {
                    return taskRun.resetAttempts().incrementIteration();
                }
                if (isDescendantOf(taskRun, flowableTaskRunId, byId)) {
                    discarded.add(taskRun);
                    return null;
                }
                return taskRun;
            })
            .filter(Objects::nonNull)
            .toList();

        ExecutionMetadata metadata = execution.getMetadata().withTaskRunStatisticPlus(TaskRunStatistic.of(discarded));

        return execution.withTaskRunList(newTaskRuns).withMetadata(metadata).withState(State.Type.RUNNING);
    }

    public Execution retryFlowable(Execution execution, String flowableTaskRunId) {
        if (execution.getTaskRunList() == null) {
            return execution.withState(State.Type.RUNNING);
        }

        Map<String, TaskRun> byId = execution.getTaskRunList().stream()
            .collect(Collectors.toMap(TaskRun::getId, t -> t));

        List<TaskRun> newTaskRuns = execution.getTaskRunList().stream()
            .map(taskRun ->
            {
                if (taskRun.getId().equals(flowableTaskRunId)) {
                    return taskRun.run();
                }

                return isDescendantOf(taskRun, flowableTaskRunId, byId)
                    ? null
                    : taskRun;
            })
            .filter(Objects::nonNull)
            .toList();

        return execution
            .withTaskRunList(newTaskRuns)
            .withState(State.Type.RUNNING);
    }

    public Execution retryLoop(Execution execution, String loopTaskRunId) throws InternalException {
        TaskRun loopTaskRun = execution.findTaskRunByTaskRunId(loopTaskRunId);
        return execution.withTaskRun(loopTaskRun.withState(State.Type.RESTARTED)).withState(State.Type.RUNNING);
    }

    private boolean isDescendantOf(TaskRun taskRun, String ancestorId, Map<String, TaskRun> byId) {
        String parentId = taskRun.getParentTaskRunId();
        while (parentId != null) {
            if (ancestorId.equals(parentId))
                return true;
            TaskRun parent = byId.get(parentId);
            parentId = parent != null ? parent.getParentTaskRunId() : null;
        }
        return false;
    }

    /**
     * Pause a flowable task: set both the taskrun and the execution to {@link State.Type#PAUSED}.
     */
    public Execution pauseFlowable(Execution execution, TaskRun updateFlowableTaskRun) throws InternalException {
        return execution.withTaskRun(updateFlowableTaskRun.withStateAndAttempt(State.Type.PAUSED)).withState(State.Type.PAUSED);
    }

    /**
     * Resume a flowable task: set both the taskrun and the execution to {@link State.Type#RUNNING},
     * unless a loop sub-execution other than the resumed one is still paused, in which case the execution is returned unchanged.
     */
    public Execution resumeFlowable(Execution execution, TaskRun updateFlowableTaskRun, String resumedSubExecutionId) throws InternalException {
        // the resumed sub-execution is excluded as its new state is not persisted yet when the restart event is handled
        List<Execution> loopSubExecutions = executionRepository.findLoopSubExecutions(execution.getTenantId(), execution.getId(), updateFlowableTaskRun.getTaskId());
        if (loopSubExecutions.stream().noneMatch(e -> e.getState().isPaused() && !e.getId().equals(resumedSubExecutionId))) {
            return execution.withTaskRun(updateFlowableTaskRun.withStateAndAttempt(State.Type.RUNNING)).withState(State.Type.RUNNING);
        }
        return execution;
    }

    public Execution create(Create createCommand, ProcessedFlow processedFlow) {
        // Governance outranks whoever starts the execution, so a key an overriding policy rule force-set is
        // dropped here and taken from the flow by the merge below.
        List<Label> supplied = ListUtils.emptyOnNull(createCommand.labels());
        List<Label> contributed = LabelService.withoutPinned(supplied, processedFlow.pinnedLabelKeys());

        Set<String> overridden = LabelService.overriddenPinnedKeys(processedFlow.flow(), supplied, processedFlow.pinnedLabelKeys());
        if (!overridden.isEmpty()) {
            log.warn(
                "Execution {} was started with label(s) {} that a governance policy pins on this flow. The flow's values are used instead.",
                createCommand.executionId(),
                overridden
            );
        }

        // Pre-seed CORRELATION_ID so Execution.newExecution() doesn't assign the auto-generated ID to it.
        // Without this, newExecution() sets correlationId = auto-id, and then toBuilder().id() overrides
        // the execution ID while leaving correlationId pointing to the discarded auto-id.
        List<Label> labels = LabelService.withCorrelationId(contributed, createCommand.executionId());

        var newExecution = Execution.newExecution(
            processedFlow.flow(),
            (x, y) -> createCommand.inputs(),
            labels,
            Optional.empty(),
            createCommand.kind()
        ).toBuilder()
            .id(createCommand.executionId())
            .originalId(createCommand.executionId())
            .build()
            .withScheduleDate(createCommand.scheduleDate())
            .withBreakpoints(createCommand.breakpoints())
            .withTrigger(createCommand.trigger());

        if (createCommand.flowRevision() != null) {
            newExecution = newExecution.withFlowRevision(createCommand.flowRevision());
        }

        if (createCommand.stateType() != null) {
            newExecution = newExecution.withState(createCommand.stateType());
        }

        if (createCommand.traceParent() != null) {
            newExecution.setTraceParent(createCommand.traceParent());
        }

        if (createCommand.fixtures() != null) {
            newExecution = newExecution.toBuilder().fixtures(createCommand.fixtures()).build();
        }

        // Carries the depth a Flow trigger's evaluate() computed before the dependsOn route rebuilt this
        // execution from the Create command; Execution.newExecution() above reset it via prebuild().
        if (createCommand.executionDepth() != null) {
            newExecution = newExecution.withMetadata(newExecution.getMetadata().withExecutionDepth(createCommand.executionDepth()));
        }

        if (createCommand.variables() != null) {
            newExecution = newExecution.withVariables(createCommand.variables());
        }

        /*
         * if (emitEvent) {
         * eventPublisher.publishEvent(CrudEvent.create(newExecution));
         * }
         */
        return newExecution;
    }

    public Execution restart(final Execution execution, Flow flow, @Nullable Integer revision) throws Exception {
        return restart(execution, flow, revision, false);
    }

    public Execution restart(final Execution execution, Flow flow, @Nullable Integer revision, boolean emitEvent) throws Exception {
        if (!execution.getState().canBeRestarted()) {
            throw new IllegalStateException(
                "Execution must be terminated and not killed to be restarted, " +
                    "current state is '" + execution.getState().getCurrent() + "' ! " +
                    "A paused execution can only be resumed or killed."
            );
        }

        final String newExecutionId = revision != null ? IdUtils.create() : null;

        // When an execution has no task runs (e.g., failed due to concurrency limit exceeded
        // before any task ran), restart it as a fresh child execution with an empty task-run list.
        if (ListUtils.isEmpty(execution.getTaskRunList())) {
            List<Label> newLabels = new ArrayList<>(ListUtils.emptyOnNull(execution.getLabels()));
            if (!newLabels.contains(new Label(Label.RESTARTED, "true"))) {
                newLabels.add(new Label(Label.RESTARTED, "true"));
            }
            Execution newExecution = execution
                .childExecution(newExecutionId, Collections.emptyList(), execution.withState(State.Type.RESTARTED).getState())
                .withMetadata(execution.getMetadata().nextAttempt())
                .withLabels(newLabels);
            if (revision != null) {
                newExecution = newExecution.withFlowRevision(revision);
            }
            if (emitEvent) {
                eventPublisher.publishEvent(CrudEvent.create(newExecution));
            }
            return newExecution;
        }

        Set<String> taskRunToRestart = this.taskRunToRestart(
            flow,
            execution,
            taskRun -> taskRun.getState().canBeRestarted()
        );

        Map<String, String> mappingTaskRunId = this.mapTaskRunId(execution, revision == null);

        List<TaskRun> newTaskRuns = execution
            .getTaskRunList()
            .stream()
            .map(
                throwFunction(
                    originalTaskRun ->
                    {
                        TaskRun newTaskRun = this.mapTaskRun(
                            flow,
                            originalTaskRun,
                            mappingTaskRunId,
                            newExecutionId,
                            State.Type.RESTARTED,
                            taskRunToRestart.contains(originalTaskRun.getId())
                        );
                        if (revision != null) {
                            taskOutputService.copyOutputs(originalTaskRun, newTaskRun);
                        }
                        return newTaskRun;
                    }
                )
            )
            .collect(Collectors.toCollection(ArrayList::new));

        this.restartNonTerminatedTaskRuns(flow, execution, newTaskRuns, taskRunToRestart, mappingTaskRunId, newExecutionId);

        // Worker task, we need to remove all child in order to be restarted
        this.removeWorkerTask(flow, execution, taskRunToRestart, mappingTaskRunId)
            .forEach(r -> newTaskRuns.removeIf(taskRun -> taskRun.getId().equals(r)));

        // We need to remove global error tasks and flowable error tasks if any
        flow
            .allErrorsWithChildren()
            .forEach(task -> newTaskRuns.removeIf(taskRun -> taskRun.getTaskId().equals(task.getId())));

        // We need to remove global finally tasks and flowable error tasks if any
        flow
            .allFinallyWithChildren()
            .forEach(task -> newTaskRuns.removeIf(taskRun -> taskRun.getTaskId().equals(task.getId())));

        // We need to remove afterExecution tasks
        ListUtils.emptyOnNull(flow.getAfterExecution())
            .forEach(task -> newTaskRuns.removeIf(taskRun -> taskRun.getTaskId().equals(task.getId())));

        execution.getTaskRunList().stream()
            .filter(taskRun -> taskRun.getState().isFailed())
            .filter(taskRun -> this.startsOverOnRestart(flow, execution, taskRun))
            .flatMap(taskRun -> this.taskRunIdsToStartOver(flow, execution, taskRun).stream())
            .map(mappingTaskRunId::get)
            .forEach(id -> newTaskRuns.removeIf(taskRun -> taskRun.getId().equals(id)));

        // Build and launch new execution
        Execution newExecution = execution
            .childExecution(
                newExecutionId,
                newTaskRuns,
                execution.withState(State.Type.RESTARTED).getState()
            );

        List<Label> newLabels = new ArrayList<>(ListUtils.emptyOnNull(execution.getLabels()));
        if (!newLabels.contains(new Label(Label.RESTARTED, "true"))) {
            newLabels.add(new Label(Label.RESTARTED, "true"));
        }
        newExecution = newExecution.withMetadata(execution.getMetadata().nextAttempt()).withLabels(newLabels);

        newExecution = revision != null ? newExecution.withFlowRevision(revision) : newExecution;

        if (emitEvent) {
            eventPublisher.publishEvent(CrudEvent.create(newExecution));
        }
        return newExecution;
    }

    private boolean startsOverOnRestart(Flow flow, Execution execution, TaskRun taskRun) {
        return flow.findTaskByTaskIdOrNull(taskRun.getTaskId()) instanceof StatefulTask task && task.startsOverOnRestart(execution, taskRun);
    }

    /** Ids of a task run that starts over and of everything under it, children being also found by task id as an onPause task run may have no parent. */
    private Set<String> taskRunIdsToStartOver(Flow flow, Execution execution, TaskRun taskRun) {
        Set<String> taskIds = flow.allTasksWithChilds(flow.findTaskByTaskIdOrNull(taskRun.getTaskId())).map(Task::getId).collect(Collectors.toSet());
        return Stream.concat(
            execution.findAllChildren(taskRun).stream(),
            execution.getTaskRunList().stream().filter(candidate -> taskIds.contains(candidate.getTaskId()))
        )
            .map(TaskRun::getId)
            .collect(Collectors.toSet());
    }

    // Non-terminated task runs (e.g., running in parallel) will never complete in the source execution, so they must be
    // restarted rather than inherited; remap from the original task runs to keep the id/parent mapping consistent.
    private void restartNonTerminatedTaskRuns(
        Flow flow,
        Execution execution,
        List<TaskRun> newTaskRuns,
        Set<String> untouchedTaskRunIds,
        Map<String, String> mappingTaskRunId,
        String newExecutionId) throws InternalException {
        List<TaskRun> nonTerminatedTaskRuns = execution.getTaskRunList()
            .stream()
            .filter(taskRun -> !untouchedTaskRunIds.contains(taskRun.getId()))
            .filter(taskRun -> !taskRun.getState().isTerminated())
            .toList();

        // The folder of a WorkingDirectory cannot be carried over, so its task runs are dropped and it runs again from its open task.
        Set<String> workingDirectoryChildrenIds = this.workerTaskChildren(
            flow,
            execution,
            nonTerminatedTaskRuns.stream().map(TaskRun::getId).collect(Collectors.toSet())
        );
        List<TaskRun> tasksToRestart = nonTerminatedTaskRuns
            .stream()
            .filter(taskRun -> !workingDirectoryChildrenIds.contains(taskRun.getId()))
            .toList();

        Set<String> taskRunToRestartMapped = Stream
            .concat(tasksToRestart.stream().map(TaskRun::getId), workingDirectoryChildrenIds.stream())
            .map(mappingTaskRunId::get)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());

        newTaskRuns.removeIf(taskRun -> taskRunToRestartMapped.contains(taskRun.getId()));

        for (TaskRun originalTaskRun : tasksToRestart) {
            newTaskRuns.add(
                this.mapTaskRun(
                    flow,
                    originalTaskRun.onRunningResend(),
                    mappingTaskRunId,
                    newExecutionId,
                    State.Type.RESTARTED,
                    true
                )
            );
        }
    }

    private Set<String> taskRunToRestart(Flow flow, Execution execution, Predicate<TaskRun> predicate) {
        // Original tasks to be restarted
        Set<String> finalTaskRunToRestart = this
            .taskRunWithAncestors(
                flow,
                execution,
                execution.getTaskRunList()
                    .stream()
                    .filter(predicate)
                    .toList()
            );

        if (finalTaskRunToRestart.isEmpty()) {
            throw new IllegalArgumentException("No task found to restart execution from!");
        }

        return finalTaskRunToRestart;
    }

    public Execution replay(final Execution execution, Flow flow, @Nullable String taskRunId, @Nullable Integer revision, Optional<String> breakpoints) throws Exception {
        if (taskRunId != null) {
            // The task run may live in a loop sub-execution (possibly nested); find the right execution to operate on
            Execution targetExecution = findExecutionWithTaskRun(execution, taskRunId)
                .map(ExecutionWithTaskRun::execution)
                .orElse(execution);
            return replay(targetExecution, flow, taskRunId, revision, breakpoints, false);
        }
        return replay(execution, flow, taskRunId, revision, breakpoints, false);
    }

    public Execution replay(final Execution execution, Flow flow, @Nullable String taskRunId, @Nullable Integer revision, Optional<String> breakpoints, boolean emitEvent) throws Exception {
        return replay(execution, flow, taskRunId, revision, breakpoints, emitEvent, IdUtils.create());
    }

    public Execution replay(final Execution execution, Flow flow, @Nullable String taskRunId, @Nullable Integer revision, Optional<String> breakpoints, boolean emitEvent,
        String newExecutionId) throws Exception {
        return replay(execution, flow, taskRunId, revision, breakpoints, emitEvent, newExecutionId, Map.of());
    }

    /**
     * @param outputOverrides outputs to save in place of the copied ones, by id of a task run the replay reuses
     */
    public Execution replay(final Execution execution, Flow flow, @Nullable String taskRunId, @Nullable Integer revision, Optional<String> breakpoints, boolean emitEvent,
        String newExecutionId, Map<String, Map<String, Object>> outputOverrides) throws Exception {
        if (taskRunId == null && !outputOverrides.isEmpty()) {
            throw new IllegalArgumentException(
                "Cannot replay execution '%s' with overridden outputs: outputs can only be overridden on a replay from a task run.".formatted(execution.getId())
            );
        }

        List<TaskRun> newTaskRuns = new ArrayList<>();
        if (taskRunId != null) {
            Set<String> taskRunToRestart = this.taskRunToRestart(
                flow,
                execution,
                taskRun -> taskRun.getId().equals(taskRunId)
            );

            TaskRun replayedTaskRun = execution.findTaskRunByTaskRunId(taskRunId);
            // unlike a restart, a replay from an onPause drops the tasks that follow it, so its Pause must be resolved again
            execution.findParents(replayedTaskRun).forEach(parent -> taskRunToRestart.add(parent.getId()));
            GraphCluster graphCluster = GraphUtils.of(flow, execution);
            if (!GraphUtils.hasTaskRun(graphCluster, taskRunId)) {
                throw new IllegalArgumentException(
                    "Cannot replay execution '%s' from task run '%s': task '%s' does not exist at the same position in revision %s of flow '%s'."
                        .formatted(execution.getId(), taskRunId, replayedTaskRun.getTaskId(), flow.getRevision(), flow.getId())
                );
            }

            Set<String> originalTaskRunToRemove = GraphUtils.successors(graphCluster, Set.of(taskRunId))
                .stream()
                .filter(task -> task instanceof AbstractGraphTask)
                .map(task -> ((AbstractGraphTask) task))
                .filter(task -> task.getTaskRun() != null)
                .map(task -> task.getTaskRun().getId())
                .filter(id -> !taskRunToRestart.contains(id))
                .collect(Collectors.toCollection(HashSet::new));

            originalTaskRunToRemove.addAll(this.workerTaskChildren(flow, execution, taskRunToRestart));

            Set<String> handlerTaskIds = this.handlerTaskIdsToRemove(execution, flow, replayedTaskRun.getTaskId(), taskRunToRestart);
            execution.getTaskRunList()
                .stream()
                .filter(taskRun -> handlerTaskIds.contains(taskRun.getTaskId()))
                .map(TaskRun::getId)
                .forEach(originalTaskRunToRemove::add);

            if (flow.findTaskByTaskIdOrNull(replayedTaskRun.getTaskId()) instanceof StatefulTask) {
                originalTaskRunToRemove.addAll(this.taskRunIdsToStartOver(flow, execution, replayedTaskRun));
            }
            // a parent that failed by itself would fail again at once after its replayed child, unless it is replayed from its errors or finally tasks
            execution.findParents(replayedTaskRun).stream()
                .filter(parent -> this.startsOverOnRestart(flow, execution, parent))
                .filter(parent -> flow.findTaskByTaskIdOrNull(parent.getTaskId()) instanceof StatefulTask task
                    && (parent.getState().isFailed() || task instanceof PausableTask && parent.getState().getCurrent().isTerminatedInError())
                    && !this.handlerTaskIds(flow, task.getErrors(), task.getFinally(), null).contains(replayedTaskRun.getTaskId()))
                .forEach(parent -> originalTaskRunToRemove.addAll(this.taskRunIdsToStartOver(flow, execution, parent)));

            List<String> notReused = outputOverrides.keySet().stream()
                .filter(id -> taskRunToRestart.contains(id) || originalTaskRunToRemove.contains(id) || execution.findTaskRunByTaskRunIdIfPresent(id).isEmpty())
                .toList();
            if (!notReused.isEmpty()) {
                throw new IllegalArgumentException(
                    "Cannot replay execution '%s' with overridden outputs: task runs %s are not reused by the replay.".formatted(execution.getId(), notReused)
                );
            }

            Map<String, String> mappingTaskRunId = this.mapTaskRunId(execution, false);

            newTaskRuns.addAll(
                execution.getTaskRunList()
                    .stream()
                    .filter(originalTaskRun -> !originalTaskRunToRemove.contains(originalTaskRun.getId()))
                    .map(throwFunction(originalTaskRun ->
                    {
                        TaskRun newTaskRun = this.mapTaskRun(
                            flow,
                            originalTaskRun,
                            mappingTaskRunId,
                            newExecutionId,
                            State.Type.RESTARTED,
                            taskRunToRestart.contains(originalTaskRun.getId())
                        );
                        Map<String, Object> override = outputOverrides.get(originalTaskRun.getId());
                        if (override == null) {
                            taskOutputService.copyOutputs(originalTaskRun, newTaskRun);
                        } else {
                            taskOutputService.saveOutputs(newTaskRun, override);
                            logEntryEmitter.emits(
                                LogEntry.of(newTaskRun, execution.getKind()).toBuilder()
                                    .attemptNumber(Math.max(newTaskRun.attemptNumber() - 1, 0))
                                    .level(Level.WARN)
                                    .timestamp(Instant.now())
                                    .thread(Thread.currentThread().getName())
                                    .message(
                                        "The outputs of this task run were replaced when replaying it from execution '%s'; the original values remain on task run '%s' there."
                                            .formatted(execution.getId(), originalTaskRun.getId())
                                    )
                                    .build()
                            );
                        }
                        return newTaskRun;
                    }))
                    .toList()
            );

            Set<String> untouchedTaskRunIds = new HashSet<>(taskRunToRestart);
            untouchedTaskRunIds.addAll(originalTaskRunToRemove);
            this.restartNonTerminatedTaskRuns(flow, execution, newTaskRuns, untouchedTaskRunIds, mappingTaskRunId, newExecutionId);
        }

        // Build and launch new execution
        Execution newExecution = execution.childExecution(
            newExecutionId,
            newTaskRuns,
            taskRunId == null ? new State() : execution.withState(State.Type.RESTARTED).getState()
        );

        List<Label> newLabels = new ArrayList<>(ListUtils.emptyOnNull(execution.getLabels()));
        newLabels.removeIf(label -> Label.REPLAYED.equals(label.key()));
        if (!newLabels.contains(new Label(Label.REPLAY, "true"))) {
            newLabels.add(new Label(Label.REPLAY, "true"));
        }
        newExecution = newExecution.withMetadata(execution.getMetadata().nextAttempt()).withLabels(newLabels)
            .withBreakpoints(breakpoints.map(s -> Arrays.stream(s.split(",")).map(Breakpoint::of).toList()).orElse(null));

        newExecution = revision != null ? applyNewRevision(flow, newExecution) : newExecution;
        copySearchableData(execution, newExecution);
        if (emitEvent) {
            eventPublisher.publishEvent(CrudEvent.create(newExecution));
        }
        return newExecution;
    }

    private void copySearchableData(Execution original, Execution replayed) {
        try {
            Set<String> alreadyIndexed = searchableDataRepository.findByExecutionId(replayed.getTenantId(), replayed.getId(), Pageable.UNPAGED)
                .stream()
                .map(SearchableData::dataId)
                .collect(Collectors.toSet());
            List<SearchableData> copied = searchableDataRepository.findByExecutionId(original.getTenantId(), original.getId(), Pageable.UNPAGED)
                .stream()
                .filter(it -> !alreadyIndexed.contains(it.dataId()))
                .map(it -> new SearchableData(it.tenantId(), replayed.getId(), it.dataId(), it.index(), it.value()))
                .toList();
            searchableDataRepository.saveBatch(copied);
        } catch (Exception e) {
            log.error("Failed to copy the searchable data of the execution '{}' to its replay '{}', they will not be searchable: {}", original.getId(), replayed.getId(), e.getMessage(), e);
        }
    }

    private Set<String> handlerTaskIdsToRemove(Execution execution, Flow flow, String replayedTaskId, Set<String> taskRunToRestart) throws InternalException {
        Set<String> staleHandlerTaskIds = new HashSet<>();
        Set<String> flowHandlerTaskIds = handlerTaskIds(flow, flow.getErrors(), flow.getFinally(), flow.getAfterExecution());
        if (!flowHandlerTaskIds.contains(replayedTaskId)) {
            staleHandlerTaskIds.addAll(flowHandlerTaskIds);
        }

        Set<String> restartedTaskIds = new HashSet<>();
        for (TaskRun taskRun : execution.getTaskRunList()) {
            if (!taskRunToRestart.contains(taskRun.getId())) {
                continue;
            }

            restartedTaskIds.add(taskRun.getTaskId());
            if (flow.findTaskByTaskId(taskRun.getTaskId()) instanceof FlowableTask<?> flowableTask) {
                Set<String> flowableHandlerTaskIds = handlerTaskIds(flow, flowableTask.getErrors(), flowableTask.getFinally(), null);
                if (!flowableHandlerTaskIds.contains(replayedTaskId)) {
                    staleHandlerTaskIds.addAll(flowableHandlerTaskIds);
                }
            }
        }

        staleHandlerTaskIds.removeAll(restartedTaskIds);
        return staleHandlerTaskIds;
    }

    private Set<String> handlerTaskIds(Flow flow, List<Task> errors, List<Task> finallyTasks, @Nullable List<Task> afterExecution) {
        return Stream.of(errors, finallyTasks, afterExecution)
            .flatMap(tasks -> ListUtils.emptyOnNull(tasks).stream())
            .flatMap(flow::allTasksWithChilds)
            .map(Task::getId)
            .collect(Collectors.toSet());
    }

    private Execution applyNewRevision(Flow flow, Execution newExecution) {
        return newExecution.withFlowRevision(flow.getRevision())
            .withVariables(flow.getVariables());
    }

    public Execution changeTaskRunState(final Execution execution, Flow flow, String taskRunId, State.Type newState) throws Exception {
        // Resolve the actual execution containing the task run — may be a loop sub-execution
        Execution targetExecution = findExecutionWithTaskRun(execution, taskRunId)
            .map(ExecutionWithTaskRun::execution)
            .orElse(execution);

        Execution newExecution = markAs(targetExecution, flow, taskRunId, newState);

        List<Label> newLabels = new ArrayList<>(ListUtils.emptyOnNull(newExecution.getLabels()));
        if (!newLabels.contains(new Label(Label.RESTARTED, "true"))) {
            newLabels.add(new Label(Label.RESTARTED, "true"));
        }
        newExecution = newExecution.withLabels(newLabels);

        // if the execution was terminated, it could have executed errors/finally/afterExecutions, we must remove them as the execution will be restarted
        if (targetExecution.getState().canChangeStatus()) {
            List<TaskRun> newTaskRuns = newExecution.getTaskRunList();
            // We need to remove global error tasks and flowable error tasks if any
            flow
                .allErrorsWithChildren()
                .forEach(task -> newTaskRuns.removeIf(taskRun -> taskRun.getTaskId().equals(task.getId())));

            // We need to remove global finally tasks and flowable error tasks if any
            flow
                .allFinallyWithChildren()
                .forEach(task -> newTaskRuns.removeIf(taskRun -> taskRun.getTaskId().equals(task.getId())));

            // We need to remove afterExecution tasks
            ListUtils.emptyOnNull(flow.getAfterExecution())
                .forEach(task -> newTaskRuns.removeIf(taskRun -> taskRun.getTaskId().equals(task.getId())));

            newExecution = newExecution.withTaskRunList(newTaskRuns);
        } else {
            throw new IllegalArgumentException("You can only change the state of a task run for a terminated non killed execution.");
        }

        eventPublisher.publishEvent(CrudEvent.of(targetExecution, newExecution));
        return newExecution;
    }

    /**
     * Find the execution (main or loop sub-execution) that contains the given task run.
     * Searches the given execution first; if not found, searches loop sub-executions.
     *
     * @param execution the parent execution to search first
     * @param taskRunId the task run ID to find
     * @return the execution and task run pair, or empty if not found in any execution
     */
    public Optional<ExecutionWithTaskRun> findExecutionWithTaskRun(Execution execution, String taskRunId) {
        Optional<TaskRun> maybeTaskRun = ListUtils.emptyOnNull(execution.getTaskRunList()).stream()
            .filter(tr -> tr.getId().equals(taskRunId))
            .findFirst();
        if (maybeTaskRun.isPresent()) {
            return Optional.of(new ExecutionWithTaskRun(execution, maybeTaskRun.get()));
        }

        // Recursively search loop sub-executions to support nested loops; span every loop task, we don't
        // know upfront which one the taskRunId belongs to
        return executionRepository.findLoopSubExecutions(execution.getTenantId(), execution.getId(), null).stream()
            .map(sub -> findExecutionWithTaskRun(sub, taskRunId))
            .filter(Optional::isPresent)
            .map(Optional::get)
            .findFirst();
    }

    public Execution markAs(final Execution execution, FlowInterface flow, String taskRunId, State.Type newState) throws Exception {
        // The task run may live in a loop sub-execution; find the right execution to operate on
        Execution targetExecution = findExecutionWithTaskRun(execution, taskRunId)
            .map(ExecutionWithTaskRun::execution)
            .orElse(execution);
        return this.markAs(targetExecution, flow, taskRunId, newState, null, null);
    }

    /**
     * Holds an execution alongside the specific task run found within it.
     *
     * @param execution the execution (main or sub-execution) that contains the task run
     * @param taskRun the task run found in that execution
     */
    public record ExecutionWithTaskRun(Execution execution, TaskRun taskRun) {
    }

    /**
     * Resumes an Approval task run with a decision; unlike {@link #resume}, the caller targets a specific task run since an execution can have several Approvals paused at once.
     */
    public Execution decide(final Execution execution, FlowInterface flow, String taskRunId, PausableTask.Decision decision, @Nullable Map<String, Object> inputs) throws Exception {
        return this.decide(execution, flow, taskRunId, decision, inputs, null, true);
    }

    /** Whether every paused task run is an Approval, so that a plain resume has nothing to resume. */
    public boolean isPausedOnApproval(Execution execution, FlowInterface flow) throws InternalException, FlowProcessingException {
        Optional<TaskRun> pausedTaskRun = this.findPausedTaskRunToResume(execution, flow);
        if (pausedTaskRun.isEmpty()) {
            return false;
        }
        final FlowWithSource flowWithSource = flow instanceof FlowWithSource fws ? fws : flowParsingService.parse(flow, false);
        return flowWithSource.findTaskByTaskId(pausedTaskRun.get().getTaskId()) instanceof Approval;
    }

    private Optional<TaskRun> findPausedTaskRunToResume(Execution execution, FlowInterface flow) throws InternalException, FlowProcessingException {
        Optional<TaskRun> firstPaused = execution.findFirstByState(State.Type.PAUSED);
        if (firstPaused.isEmpty()) {
            return firstPaused;
        }
        final FlowWithSource flowWithSource = flow instanceof FlowWithSource fws ? fws : flowParsingService.parse(flow, false);
        for (TaskRun taskRun : execution.getTaskRunList()) {
            if (taskRun.getState().getCurrent() == State.Type.PAUSED && !(flowWithSource.findTaskByTaskId(taskRun.getTaskId()) instanceof Approval)) {
                return Optional.of(taskRun);
            }
        }
        return firstPaused;
    }

    /** Throws an {@link IllegalArgumentException} when {@code decide} would refuse the decision, so callers can reject it before emitting a command. */
    public void validateDecision(final Execution execution, FlowInterface flow, String taskRunId, PausableTask.Decision decision) throws Exception {
        Approval approval = this.findPausedApproval(execution, flow, taskRunId);
        final FlowWithSource flowWithSource = flow instanceof FlowWithSource fws ? fws : flowParsingService.parse(flow, false);

        this.validateDecisionComment(flowWithSource, approval, execution, execution.findTaskRunByTaskRunId(taskRunId), decision);
    }

    /**
     * {@code resumed} supplies the reviewer identity; its target state is ignored since a decided Approval always resumes RUNNING.
     * {@code notifyLoopParent} is false for a caller that notifies the Loop parent itself, as the expired-delay path does for a Pause.
     */
    public Execution decide(final Execution execution, FlowInterface flow, String taskRunId, PausableTask.Decision decision, @Nullable Map<String, Object> inputs,
        @Nullable PausableTask.Resumed resumed, boolean notifyLoopParent) throws Exception {
        Approval approval = this.findPausedApproval(execution, flow, taskRunId);
        this.validateDecision(execution, flow, taskRunId, decision);

        final FlowWithSource flowWithSource = flow instanceof FlowWithSource fws ? fws : flowParsingService.parse(flow, false);

        PausableTask.Resumed _resumed = resumed != null ? resumed : PausableTask.Resumed.now(State.Type.RUNNING);
        Execution decidedExecution = this.markAs(execution, flowWithSource, taskRunId, State.Type.RUNNING, inputs, _resumed, decision);
        TaskRun decidedTaskRun = decidedExecution.findTaskRunByTaskRunId(taskRunId);

        this.eventPublisher.publishEvent(new ExecutionResumedEvent(execution, decidedExecution, decidedTaskRun, decision, State.Type.RUNNING, inputs, approval.resumeInputs()));
        approvalRequestHandler.decided(decidedExecution, decidedTaskRun, approval, decision, _resumed);
        if (notifyLoopParent) {
            this.notifyLoopParent(decidedExecution, decidedExecution.getState().getCurrent());
        }
        return decidedExecution;
    }

    /** Throws an {@link IllegalArgumentException} when {@code cancelApproval} would refuse, so callers can reject it before emitting a command. */
    public void validateCancelApproval(final Execution execution, FlowInterface flow, String taskRunId) throws Exception {
        this.findPausedApproval(execution, flow, taskRunId);
    }

    /** Ends an Approval request without a decision: neither a branch nor {@code finally} runs, and the task run is cancelled. */
    public Execution cancelApproval(final Execution execution, FlowInterface flow, String taskRunId, @Nullable PausableTask.Resumed resumed, boolean bulk) throws Exception {
        Approval approval = this.findPausedApproval(execution, flow, taskRunId);

        final FlowWithSource flowWithSource = flow instanceof FlowWithSource fws ? fws : flowParsingService.parse(flow, false);
        Execution cancelled = this.markAs(execution, flowWithSource, taskRunId, State.Type.CANCELLED, null, resumed != null ? resumed : PausableTask.Resumed.now(State.Type.CANCELLED));
        TaskRun cancelledTaskRun = cancelled.findTaskRunByTaskRunId(taskRunId);
        this.eventPublisher.publishEvent(new ExecutionResumedEvent(execution, cancelled, cancelledTaskRun, null, State.Type.CANCELLED, null, null));
        approvalRequestHandler.closed(cancelled, cancelledTaskRun, approval, ApprovalRequestHandler.Resolution.CANCELLED, resumed, bulk);
        this.notifyLoopParent(cancelled, State.Type.RESTARTED);
        this.notifyLoopParent(cancelled, cancelled.getState().getCurrent());
        return cancelled;
    }

    private void notifyLoopParent(Execution execution, State.Type state) throws QueueException {
        if (execution.getKind() == ExecutionKind.LOOP) {
            loopExecutionEventQueue.emit(new LoopExecutionEvent(execution.getLoopRun(), execution.getId(), state, null, null));
        }
    }

    private Approval findPausedApproval(final Execution execution, FlowInterface flow, String taskRunId) throws Exception {
        TaskRun taskRun = execution.findTaskRunByTaskRunId(taskRunId);
        final FlowWithSource flowWithSource = flow instanceof FlowWithSource fws ? fws : flowParsingService.parse(flow, false);
        if (!(flowWithSource.findTaskByTaskId(taskRun.getTaskId()) instanceof Approval approval)) {
            throw new IllegalArgumentException("Task run '%s' is not an Approval task.".formatted(taskRunId));
        }
        if (taskRun.getState().getCurrent() != State.Type.PAUSED) {
            throw new IllegalArgumentException("Task run '%s' is not paused.".formatted(taskRunId));
        }
        return approval;
    }

    private void validateDecisionComment(FlowInterface flow, Approval approval, Execution execution, TaskRun taskRun, PausableTask.Decision decision) {
        RunContext runContext = runContextFactory.of(flow, approval, execution, taskRun);
        Approval.CommentRequired commentRequired;
        try {
            commentRequired = runContext.render(approval.getCommentRequired())
                .as(Approval.CommentRequired.class)
                .orElse(Approval.CommentRequired.NEVER);
        } catch (IllegalVariableEvaluationException e) {
            throw new IllegalArgumentException("Task run '%s' has an invalid commentRequired: %s".formatted(taskRun.getId(), e.getMessage()), e);
        }

        boolean required = switch (commentRequired) {
            case ALWAYS -> decision.type() != PausableTask.Decision.Type.EXPIRED;
            case ON_APPROVE -> decision.type() == PausableTask.Decision.Type.APPROVED;
            case ON_DENY -> decision.type() == PausableTask.Decision.Type.DENIED;
            case NEVER -> false;
        };

        if (required && (decision.comment() == null || decision.comment().isBlank())) {
            throw new IllegalArgumentException("Task run '%s' requires a comment when its decision is %s.".formatted(taskRun.getId(), decision.type()));
        }
        if (decision.comment() != null && decision.comment().length() > APPROVAL_COMMENT_MAX_LENGTH) {
            throw new IllegalArgumentException("The comment of a decision cannot exceed %d characters.".formatted(APPROVAL_COMMENT_MAX_LENGTH));
        }
    }

    private Execution markAs(final Execution execution, FlowInterface flow, String taskRunId, State.Type newState, @Nullable Map<String, Object> onResumeInputs,
        @Nullable PausableTask.Resumed resumed) throws Exception {
        return this.markAs(execution, flow, taskRunId, newState, onResumeInputs, resumed, null);
    }

    private Execution markAs(final Execution execution, FlowInterface flow, String taskRunId, State.Type newState, @Nullable Map<String, Object> onResumeInputs,
        @Nullable PausableTask.Resumed resumed, @Nullable PausableTask.Decision decision) throws Exception {
        Execution newExecution = execution.withMetadata(execution.getMetadata().nextAttempt());

        final FlowWithSource flowWithSource = flow instanceof FlowWithSource fws ? fws : flowParsingService.parse(flow, false);

        Set<String> taskRunToRestart = this.taskRunToRestart(
            flowWithSource,
            execution,
            taskRun -> taskRun.getId().equals(taskRunId)
        );

        for (String s : taskRunToRestart) {
            TaskRun originalTaskRun = newExecution.findTaskRunByTaskRunId(s);
            Task task = flowWithSource.findTaskByTaskId(originalTaskRun.getTaskId());
            boolean isFlowable = task.isFlowable();

            if (!isFlowable || s.equals(taskRunId)) {
                TaskRun newTaskRun;

                State.Type targetState = newState;
                if (task instanceof PausableTask pausableTask) {
                    State.Type terminalState = newState == State.Type.RUNNING ? State.Type.SUCCESS : newState;
                    PausableTask.Resumed _resumed = resumed != null ? resumed : PausableTask.Resumed.now(terminalState);
                    Map<String, Object> outputs = pausableTask.resumeOutputs(onResumeInputs, _resumed, decision);
                    // keeps what the task recorded while paused (an Approval's 'url' and 'title'), which resumeOutputs() does not know about
                    taskOutputService.saveOutputs(originalTaskRun, MapUtils.merge(taskOutputService.getOutputs(originalTaskRun), outputs));

                    targetState = pausableTask.resumedTaskRunState(newState);
                }
                newTaskRun = originalTaskRun.withState(targetState);

                if (!ListUtils.isEmpty(originalTaskRun.getAttempts())) {
                    List<TaskRunAttempt> attempts = new ArrayList<>(originalTaskRun.getAttempts());
                    attempts.set(attempts.size() - 1, attempts.getLast().withState(targetState));
                    newTaskRun = newTaskRun.withAttempts(attempts);
                }

                newExecution = newExecution.withTaskRun(newTaskRun);
            } else {
                newExecution = newExecution.withTaskRun(originalTaskRun.withState(State.Type.RUNNING));
            }
        }

        if (newExecution.getTaskRunList().stream().anyMatch(t -> t.getState().getCurrent() == State.Type.PAUSED)) {
            // there are still some tasks paused, this can occur with parallel pause
            return newExecution;
        }

        // we need to cancel immediately or the executor will process the next task if it's restarted.
        return newState == State.Type.CANCELLED ? newExecution.withState(State.Type.CANCELLED) : newExecution.withState(State.Type.RESTARTED);
    }

    public Execution markWithTaskRunAs(final Execution execution, String taskRunId, State.Type newState, Boolean markParents) throws Exception {
        TaskRun taskRun = execution.findTaskRunByTaskRunId(taskRunId);
        Execution updatedExecution = execution.withTaskRun(taskRun.withState(newState));

        // A loop sub-execution's top-level task runs have a parent (the Loop) that lives in the parent execution.
        if (markParents && taskRun.getParentTaskRunId() != null && execution.findTaskRunByTaskRunIdIfPresent(taskRun.getParentTaskRunId()).isPresent()) {
            return this.markWithTaskRunAs(updatedExecution, taskRun.getParentTaskRunId(), newState, true);
        }

        return updatedExecution.withState(newState);
    }

    public PurgeResult purge(
        Boolean purgeExecution,
        Boolean purgeLog,
        Boolean purgeMetric,
        Boolean purgeStorage,
        @Nullable String tenantId,
        @Nullable String namespace,
        @Nullable String flowId,
        @Nullable ZonedDateTime startDate,
        @Nullable ZonedDateTime endDate,
        @Nullable List<State.Type> state,
        int batchSize) throws IOException {
        PurgeResult purgeResult = this.executionRepository
            .find(
                null,
                tenantId,
                null,
                namespace,
                flowId,
                startDate,
                endDate,
                state,
                null,
                null,
                true
            )
            .buffer(batchSize)
            .map(throwFunction(executions ->
            {
                PurgeResult.PurgeResultBuilder<?, ?> builder = PurgeResult.builder();

                if (purgeExecution) {
                    builder.executionsCount(this.executionRepository.purge(executions));
                    builder.taskOutputsCount(this.taskOutputService.purge(executions));
                    builder.executionOutputsCount(this.executionOutputService.purge(executions));
                    builder.checkpointsCount(this.checkpointRepository.purge(executions));
                    builder.searchableOutputsCount(this.searchableDataRepository.purge(executions));
                    this.executionDataPurgers.forEach(purger -> purger.purge(executions));
                }

                if (purgeLog) {
                    builder.logsCount(this.logRepository.purge(executions));
                }

                if (purgeMetric) {
                    builder.metricsCount(this.metricRepository.purge(executions));
                }

                if (purgeStorage) {
                    int storagesCount = 0;
                    for (Execution execution : executions) {
                        URI uri = StorageContext.forExecution(execution).getExecutionStorageURI(StorageContext.KESTRA_SCHEME);
                        storagesCount += storageInterface.deleteByPrefix(execution.getTenantId(), execution.getNamespace(), uri).size();
                    }
                    builder.storagesCount(storagesCount);
                }

                return (PurgeResult) builder.build();
            }))
            .reduce(
                (a, b) -> a
                    .toBuilder()
                    .executionsCount(a.getExecutionsCount() + b.getExecutionsCount())
                    .logsCount(a.getLogsCount() + b.getLogsCount())
                    .storagesCount(a.getStoragesCount() + b.getStoragesCount())
                    .metricsCount(a.getMetricsCount() + b.getMetricsCount())
                    .executionOutputsCount(a.getExecutionOutputsCount() + b.getExecutionOutputsCount())
                    .taskOutputsCount(a.getTaskOutputsCount() + b.getTaskOutputsCount())
                    .checkpointsCount(a.getCheckpointsCount() + b.getCheckpointsCount())
                    .searchableOutputsCount(a.getSearchableOutputsCount() + b.getSearchableOutputsCount())
                    .build()
            )
            .block();

        if (purgeResult != null) {
            return purgeResult;
        }

        return PurgeResult.builder().build();
    }

    public void delete(
        Execution execution,
        boolean deleteLogs,
        boolean deleteMetrics,
        boolean deleteStorage) throws IOException {
        this.executionRepository.purge(execution);
        this.taskOutputService.purge(List.of(execution));
        this.executionOutputService.purge(List.of(execution));
        this.checkpointRepository.purge(List.of(execution));
        this.searchableDataRepository.purge(List.of(execution));
        this.executionDataPurgers.forEach(purger -> purger.purge(List.of(execution)));

        // A deleted execution never terminates, so release the trigger lock it may still hold.
        if (!execution.getState().isTerminated()) {
            try {
                TriggerExecutionDeleted.of(execution).ifPresent(triggerEventQueue::send);
            } catch (KestraRuntimeException e) {
                // The execution row is already purged: finish the deletion and leave the lock to a manual unlock.
                log.error("Unable to release the trigger lock of deleted execution '{}'", execution.getId(), e);
            }
        }

        if (deleteLogs) {
            this.logRepository.purge(execution);
        }

        if (deleteMetrics) {
            this.metricRepository.purge(execution);
        }

        if (deleteStorage) {
            URI uri = StorageContext.forExecution(execution).getExecutionStorageURI(StorageContext.KESTRA_SCHEME);
            storageInterface.deleteByPrefix(execution.getTenantId(), execution.getNamespace(), uri);
        }
    }

    /**
     * Resume a paused execution to a new state.
     * The execution must be paused or this call will be a no-op.
     *
     * @param execution the execution to resume
     * @param newState should be RUNNING or KILLING, other states may lead to undefined behavior
     * @param flow the flow of the execution
     * @return the execution in the new state.
     * @throws Exception if the state of the execution cannot be updated
     */
    public Execution resume(Execution execution, FlowInterface flow, State.Type newState, PausableTask.Resumed resumed) throws Exception {
        return this.resume(execution, flow, newState, null, resumed);
    }

    /**
     * Validates the inputs for an execution to be resumed.
     * <p>
     * The execution must be paused or this call will be a no-op.
     *
     * @param execution the execution to resume
     * @param flow the flow of the execution
     * @return the execution in the new state.
     */
    public Mono<List<InputAndValue>> validateForResume(final Execution execution, FlowInterface flow) {
        return getFirstPausedTaskOr(execution, flow)
            .flatMap(task ->
            {
                if (task.isPresent() && task.get() instanceof PausableTask pausableTask) {
                    return Mono.just(flowInputOutput.resolveResumeInputs(pausableTask.resumeInputs(), flow, execution, Map.of()));
                } else {
                    return Mono.just(Collections.emptyList());
                }
            });
    }

    /**
     * Resume a paused execution to a new state.
     * <p>
     * The execution must be paused or this call will be a no-op.
     *
     * @param execution the execution to resume
     * @param flow the flow of the execution
     * @param inputs the onResume inputs
     * @return the execution in the new state.
     */
    public Mono<List<InputAndValue>> validateForResume(final Execution execution, Flow flow, @Nullable Publisher<CompletedPart> inputs) {
        return getFirstPausedTaskOr(execution, flow)
            .flatMap(task ->
            {
                if (task.isPresent() && task.get() instanceof PausableTask pausableTask) {
                    return flowInputOutput.validateResumeInputs(pausableTask.resumeInputs(), flow, execution, inputs);
                } else {
                    return Mono.just(Collections.emptyList());
                }
            });
    }

    /**
     * Resume a paused execution to a new state.
     * The execution must be paused or this call will be a no-op.
     *
     * @param execution the execution to resume
     * @param flow the flow of the execution
     * @param inputs the onResume inputs
     * @return the execution in the new state.
     */
    public Mono<Map<String, Object>> readInputs(final Execution execution, FlowInterface flow, @Nullable Publisher<CompletedPart> inputs) {
        return getFirstPausedTaskOr(execution, flow)
            .flatMap(task ->
            {
                if (task.isPresent() && task.get() instanceof PausableTask pausableTask) {
                    return flowInputOutput.readExecutionInputs(pausableTask.resumeInputs(), flow, execution, inputs);
                } else {
                    return Mono.just(Collections.<String, Object> emptyMap());
                }
            })
            .handle((resumeInputs, sink) ->
            {
                try {
                    sink.next(resumeInputs);
                } catch (Exception e) {
                    sink.error(e);
                }
            });
    }

    /**
     * Same as {@link #readInputs(Execution, FlowInterface, Publisher)}, with the onResume inputs already parsed.
     */
    public Mono<Map<String, Object>> readResumeInputs(final Execution execution, final FlowInterface flow, final Map<String, ?> inputs) {
        return getFirstPausedTaskOr(execution, flow)
            .map(
                task -> task.isPresent() && task.get() instanceof PausableTask pausableTask
                    ? flowInputOutput.readExecutionInputs(pausableTask.resumeInputs(), flow, execution, inputs)
                    : Collections.<String, Object> emptyMap()
            );
    }

    /** Validates the reviewer inputs of the Approval task run {@code taskRunId}. */
    public Mono<List<InputAndValue>> validateForReview(final Execution execution, Flow flow, String taskRunId, @Nullable Publisher<CompletedPart> inputs) {
        return getTaskOr(execution, flow, taskRunId)
            .flatMap(task ->
            {
                if (task.isPresent() && task.get() instanceof PausableTask pausableTask) {
                    return flowInputOutput.validateExecutionInputs(pausableTask.resumeInputs(), flow, execution, inputs);
                } else {
                    return Mono.just(Collections.emptyList());
                }
            });
    }

    /** Reads the reviewer inputs of the Approval task run {@code taskRunId}. */
    public Mono<Map<String, Object>> readReviewInputs(final Execution execution, FlowInterface flow, String taskRunId, @Nullable Publisher<CompletedPart> inputs) {
        return getTaskOr(execution, flow, taskRunId)
            .flatMap(task ->
            {
                if (task.isPresent() && task.get() instanceof PausableTask pausableTask) {
                    return flowInputOutput.readExecutionInputs(pausableTask.resumeInputs(), flow, execution, inputs);
                } else {
                    return Mono.just(Collections.<String, Object> emptyMap());
                }
            });
    }

    private Mono<Optional<Task>> getTaskOr(Execution execution, FlowInterface flow, String taskRunId) {
        return Mono.create(sink ->
        {
            try {
                final FlowWithSource flowWithSource = flow instanceof FlowWithSource fws ? fws : flowParsingService.parse(flow, false);
                sink.success(Optional.of(flowWithSource.findTaskByTaskId(execution.findTaskRunByTaskRunId(taskRunId).getTaskId())));
            } catch (InternalException | FlowProcessingException e) {
                sink.error(e);
            }
        });
    }

    private Mono<Optional<Task>> getFirstPausedTaskOr(Execution execution, FlowInterface flow) {
        return Mono.create(sink ->
        {
            try {
                final FlowWithSource flowWithSource = flow instanceof FlowWithSource fws ? fws : flowParsingService.parse(flow, false);
                var runningTaskRun = this.findPausedTaskRunToResume(execution, flowWithSource)
                    .map(throwFunction(task -> flowWithSource.findTaskByTaskId(task.getTaskId())));
                sink.success(runningTaskRun);
            } catch (InternalException | FlowProcessingException e) {
                sink.error(e);
            }
        });
    }

    /**
     * Resume a paused execution to a new state.
     * The execution must be paused or this call will throw an IllegalArgumentException.
     *
     * @param execution the execution to resume
     * @param newState should be RUNNING or KILLING, other states may lead to undefined behavior
     * @param flow the flow of the execution
     * @param inputs the onResume inputs
     * @return the execution in the new state.
     * @throws Exception if the state of the execution cannot be updated
     */
    public Execution resume(final Execution execution, FlowInterface flow, State.Type newState, @Nullable Map<String, Object> inputs, @Nullable PausableTask.Resumed resumed) throws Exception {
        var pausedTaskRun = newState == State.Type.KILLING ? execution.findFirstByState(State.Type.PAUSED) : this.findPausedTaskRunToResume(execution, flow);

        Execution unpausedExecution;
        List<Input<?>> inputDefinitions = null;
        if (pausedTaskRun.isPresent()) {
            final FlowWithSource flowWithSource = flow instanceof FlowWithSource fws ? fws : flowParsingService.parse(flow, false);
            Task task = flowWithSource.findTaskByTaskId(pausedTaskRun.get().getTaskId());
            if (task instanceof Loop) {
                // find the first loop sub-execution that is paused and its corresponding taskrun
                var subExecution = executionRepository.findLoopSubExecutions(execution.getTenantId(), execution.getId(), task.getId())
                    .stream()
                    .filter(e -> e.getState().isPaused())
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("No paused loop sub-execution found"));
                return resume(subExecution, flow, newState, inputs, resumed);
            } else {
                if (newState != State.Type.KILLING && task instanceof Approval) {
                    throw new IllegalArgumentException(APPROVAL_RESUME_REFUSED.formatted(execution.getId()));
                }
                unpausedExecution = this.markAs(execution, flow, pausedTaskRun.get().getId(), newState, inputs, resumed);
                // a kill must end every paused task run (e.g. pauses inside a Parallel), not only the first one, or the execution stays KILLING
                Optional<TaskRun> nextPausedTaskRun;
                while (newState == State.Type.KILLING && (nextPausedTaskRun = unpausedExecution.findFirstByState(State.Type.PAUSED)).isPresent()) {
                    unpausedExecution = this.markAs(unpausedExecution, flow, nextPausedTaskRun.get().getId(), newState, inputs, resumed);
                }
                inputDefinitions = task instanceof PausableTask pausableTask ? pausableTask.resumeInputs() : null;
            }
        } else {
            // we are in a manual execution pause, not triggered by the Pause task, so we just switch the execution to the new state.
            if (!execution.getState().isPaused()) {
                throw new IllegalArgumentException("The execution is not paused");
            }
            unpausedExecution = execution.withState(newState);
        }

        this.eventPublisher.publishEvent(
            newState == State.Type.KILLING
                ? CrudEvent.of(execution, unpausedExecution)
                : new ExecutionResumedEvent(execution, unpausedExecution, pausedTaskRun.orElse(null), null, newState, inputs, inputDefinitions)
        );
        this.notifyLoopParent(unpausedExecution, unpausedExecution.getState().getCurrent());
        return unpausedExecution;
    }

    /**
     * Pause a running execution.
     * The execution must be running or this call will throw an IllegalArgumentException.
     *
     * @param execution the execution to resume
     * @return the execution in the new state.
     * @throws Exception if the state of the execution cannot be updated
     */
    public Execution pause(final Execution execution) throws Exception {
        if (!execution.getState().isRunning()) {
            throw new IllegalArgumentException("The execution is not running");
        }

        var pausedExecution = execution.withState(State.Type.PAUSED);

        this.eventPublisher.publishEvent(CrudEvent.of(execution, pausedExecution));
        return pausedExecution;
    }

    /**
     * Lookup for all subflow executions triggered by given execution id, and returns all the relevant
     * {@link ExecutionKilled events} that should be requested. This method is not responsible for executing the events.
     *
     * @param tenantId of the parent execution.
     * @param executionId of the parent execution.
     * @return a {@link Flux} of zero or more {@link ExecutionKilled}.
     */
    public Flux<ExecutionKilledExecution> killSubflowExecutions(final String tenantId, final String executionId) {
        // Lookup for all executions triggered by the current execution being killed.
        Flux<Execution> executions = executionRepository.findAllByTriggerExecutionId(
            tenantId,
            executionId
        );

        // For each child execution not already KILLED, send
        // subsequent kill events (that will be re-handled by the Executor).

        return executions
            // a Flow trigger execution also references the execution that triggered it, but it is not its subflow
            .filter(ExecutableUtils::isSubflow)
            .filter(childExecution ->
            {
                State state = childExecution.getState();
                return state.getCurrent() != State.Type.KILLING && state.getCurrent() != State.Type.KILLED;
            })
            .map(
                childExecution -> ExecutionKilledExecution
                    .builder()
                    .executionId(childExecution.getId())
                    .isOnKillCascade(true)
                    .state(ExecutionKilled.State.REQUESTED) // Event will be reentrant in the Executor.
                    .tenantId(tenantId)
                    .build()
            );
    }

    /**
     * Whether killing the execution would still stop something: a task not yet terminated (including
     * afterExecution tasks), or, when cascading, a direct subflow execution that is not terminated.
     */
    public boolean hasWorkToKill(Flow flow, Execution execution, boolean isOnKillCascade) {
        if (!isTerminated(flow, execution)) {
            return true;
        }

        if (!isOnKillCascade) {
            return false;
        }

        return Boolean.TRUE.equals(
            executionRepository.findAllByTriggerExecutionId(execution.getTenantId(), execution.getId())
                .any(child -> !child.getState().isTerminated())
                .block()
        );
    }

    /**
     * Lookup for all loop sub-executions created by the given execution that are still running or paused,
     * and returns the relevant {@link ExecutionKilledExecution} events that should be requested.
     * This method is not responsible for executing the events.
     *
     * @param tenantId of the parent execution.
     * @param executionId of the parent execution.
     * @return a list of zero or more {@link ExecutionKilledExecution}.
     */
    public List<ExecutionKilledExecution> killLoopSubExecutions(final String tenantId, final String executionId) {
        return executionRepository.findLoopSubExecutions(tenantId, executionId, null)
            .stream()
            .filter(subExecution -> subExecution.getState().isRunning() || subExecution.getState().isPaused() || subExecution.getState().isBreakpoint())
            .map(
                subExecution -> (ExecutionKilledExecution) ExecutionKilledExecution.builder()
                    .executionId(subExecution.getId())
                    .isOnKillCascade(true)
                    .state(ExecutionKilled.State.REQUESTED)
                    .tenantId(tenantId)
                    .build()
            )
            .toList();
    }

    /**
     * Finds the last failing loop sub-execution associated with the given loop task run.
     * Used when restarting an execution to identify which sub-execution needs to be restarted.
     *
     * @param execution the parent execution
     * @param loopTaskRun the Loop task run in the parent execution
     * @return the last restartable sub-execution for that loop task run, if any
     */
    public Optional<Execution> findLastFailingLoopSubExecution(Execution execution, TaskRun loopTaskRun) {
        return executionRepository.findLoopSubExecutions(execution.getTenantId(), execution.getId(), loopTaskRun.getTaskId())
            .stream()
            .filter(sub -> sub.getLoopRun() != null && sub.getLoopRun().taskRunId().equals(loopTaskRun.getId()))
            .filter(sub -> sub.getState().canBeRestarted())
            .max(Comparator.comparingInt(sub -> sub.getLoopRun().index()));
    }

    public List<Execution> findFailingLoopSubExecutions(Execution execution, TaskRun loopTaskRun) {
        return executionRepository.findLoopSubExecutions(execution.getTenantId(), execution.getId(), loopTaskRun.getTaskId())
            .stream()
            .filter(sub -> sub.getLoopRun() != null && sub.getLoopRun().taskRunId().equals(loopTaskRun.getId()))
            .filter(sub -> sub.getState().getCurrent() == State.Type.FAILED)
            .sorted(Comparator.comparingInt(sub -> sub.getLoopRun().index()))
            .toList();
    }

    /**
     * Kill an execution.
     *
     * @return the execution in a KILLING state if not already terminated
     */
    public Execution kill(Execution execution, FlowInterface flow, Optional<State.Type> afterKillState) {
        // We afford the double kill potential (KILLING & afterKillState != null) to ensure we put the afterKillState
        if ((execution.getState().getCurrent() == State.Type.KILLING && afterKillState.isEmpty()) || execution.getState().isTerminated()) {
            return execution;
        }

        if (execution.getState().getCurrent() != State.Type.KILLING) {
            this.closeOpenApprovals(execution, flow, ApprovalRequestHandler.Resolution.KILLED);
        }

        Execution newExecution;
        State.Type killingOrAfterKillState = afterKillState.orElse(State.Type.KILLING);
        if (execution.getState().isPaused()) {
            // Must be resumed and killed, no need to send killing event to the worker as the execution is not executing anything in it.
            // An edge case can exist where the execution is resumed automatically before we resume it with a killing.
            try {
                newExecution = this.resume(execution, flow, State.Type.KILLING, null);
                newExecution = newExecution.withState(killingOrAfterKillState);
            } catch (Exception e) {
                // if we cannot resume, we set it anyway to killing, so we don't throw
                log.warn("Unable to resume a paused execution before killing it", e);
                newExecution = execution.withState(killingOrAfterKillState);
            }
        } else if (execution.getState().isBreakpoint()) {
            // Taskruns waiting at a breakpoint are never sent to a worker, so back to CREATED they are killed as never-run taskruns by the executor.
            newExecution = execution
                .withTaskRunList(breakpointTaskRunsToCreated(execution))
                .withState(killingOrAfterKillState);
        } else {
            newExecution = execution.withState(killingOrAfterKillState);
        }

        // Because this method is expected to be called by the Executor we can return the Execution
        // immediately without publishing a CrudEvent like it's done on pause/resume method.
        return newExecution;
    }

    public Execution kill(Execution execution, FlowInterface flow) {
        return this.kill(execution, flow, Optional.empty());
    }

    /** Closes the approval requests of an execution about to be deleted, loop sub-executions included, so that none stays open for an execution that no longer exists. */
    public void cancelOpenApprovals(Execution execution, FlowInterface flow) {
        if (execution.getState().isTerminated()) {
            return;
        }

        this.closeOpenApprovals(execution, flow, ApprovalRequestHandler.Resolution.CANCELLED);

        executionRepository.findLoopSubExecutions(execution.getTenantId(), execution.getId(), null).stream()
            .filter(subExecution -> !subExecution.getState().isTerminated())
            .forEach(subExecution -> this.closeOpenApprovals(subExecution, flow, ApprovalRequestHandler.Resolution.CANCELLED));
    }

    private void closeOpenApprovals(Execution execution, FlowInterface flow, ApprovalRequestHandler.Resolution resolution) {
        for (TaskRun taskRun : ListUtils.emptyOnNull(execution.getTaskRunList())) {
            try {
                final FlowWithSource flowWithSource = flow instanceof FlowWithSource fws ? fws : flowParsingService.parse(flow, false);
                if (flowWithSource.findTaskByTaskId(taskRun.getTaskId()) instanceof Approval approval && this.isAwaitingDecision(taskRun)) {
                    approvalRequestHandler.closed(execution, taskRun, approval, resolution, null, false);
                }
            } catch (Exception e) {
                log.warn("Unable to close the approval request of task run '{}'", taskRun.getId(), e);
            }
        }
    }

    private boolean isAwaitingDecision(TaskRun taskRun) throws InternalException {
        State.Type current = taskRun.getState().getCurrent();
        boolean waiting = current == State.Type.RUNNING || current == State.Type.PAUSING || current == State.Type.PAUSED;
        return waiting && taskOutputService.getOutputs(taskRun).get(Approval.DECISION_OUTPUT) == null;
    }

    /**
     * Start the given execution and block the calling thread until it reaches a terminal state, then
     * return the terminal {@link Execution} (with computed flow-level outputs).
     * <p>
     * MUST only be called from a blocking-friendly thread (e.g. {@code TaskExecutors.IO}), never from a
     * worker thread or a Netty event loop: a bounded worker pool blocking on a child execution can
     * deadlock once slots are exhausted.
     * <p>
     * Polls the execution repository rather than the streaming service: a fast execution can terminate
     * before any streaming subscriber is registered for its id. If the timeout elapses (or the calling
     * thread is interrupted) the still-running orphan execution is asked to stop, to avoid a resource leak.
     *
     * @param execution the execution to start
     * @param flow the flow associated with the execution
     * @param timeout the maximum time to wait for the execution to terminate
     * @return the terminal execution
     */
    public Execution runAndWait(Execution execution, Flow flow, Duration timeout) {
        try {
            // wait for the executor to confirm the Create command, then poll until a terminal state
            emitCreateAndAwait(execution);

            return Await.await()
                .atMost(timeout)
                .pollInterval(Duration.ofMillis(100))
                .until(
                    () -> executionRepository.findById(execution.getTenantId(), execution.getId()).orElse(null),
                    terminal -> terminal != null && isFullyTerminated(flow, terminal)
                );
        } catch (RuntimeException e) {
            // timeout, failed confirmation, or interruption: the child execution may still be running on
            // the executor, request its kill so we don't leak a runaway execution.
            requestKill(execution);
            throw e;
        }
    }

    /**
     * Emit a {@link Create} command for the execution and block until the executor confirms it processed
     * the command. Mirrors the start path used by webhook executions but kept here so blocking, repository
     * -polling callers (e.g. the {@code subflow()} function) don't depend on the WebhookService.
     */
    private void emitCreateAndAwait(Execution execution) {
        Optional<String> traceParent = TracePropagation.traceParent(openTelemetry, io.opentelemetry.context.Context.current());

        Create command = Create.of(new ExecutionId(execution.getTenantId(), execution.getNamespace(), execution.getFlowId(), execution.getId(), execution.getFlowRevision()))
            .withKind(execution.getKind())
            .withTrigger(execution.getTrigger())
            .withLabels(execution.getLabels())
            .withInputs(execution.getInputs())
            .withTraceParent(traceParent.orElse(null));

        asyncOperationWaiter.submit(
            execution.getId(),
            operationId ->
            {
                try {
                    executionCommandQueue.emit(command.withOperationId(operationId));
                    eventPublisher.publishEvent(CrudEvent.create(execution));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            },
            asyncOperationsConfiguration.waitTimeout()
        ).block(asyncOperationsConfiguration.waitTimeout());
    }

    private boolean isFullyTerminated(Flow flow, Execution execution) {
        return isTerminated(flow, execution)
            && ListUtils.emptyOnNull(execution.getTaskRunList()).stream().allMatch(taskRun -> taskRun.getState().isTerminated());
    }

    /**
     * Asks the executor to kill the execution, without waiting for it. A failure to emit the request is logged
     * and not rethrown.
     */
    public void requestKill(Execution execution) {
        try {
            killQueue.emit(
                ExecutionKilledExecution.builder()
                    .executionId(execution.getId())
                    .state(ExecutionKilled.State.REQUESTED)
                    .tenantId(execution.getTenantId())
                    .build()
            );
        } catch (Exception e) {
            log.warn("Unable to request kill of execution '{}'", execution.getId(), e);
        }
    }

    /**
     * Climb up the hierarchy of parent taskruns and kill them all.
     */
    public Execution killParentTaskruns(TaskRun taskRun, Execution execution) throws InternalException {
        if (execution.getTaskRunList() == null) {
            return execution;
        }

        Optional<TaskRun> maybeParent = execution.getTaskRunList().stream()
            .filter(tr -> tr.getId().equals(taskRun.getParentTaskRunId()))
            .findFirst();
        // Parent may live in a different execution (e.g., a Loop task run in the parent execution when this is a Loop sub-execution).
        // Skip kill propagation in that case, this is handled directly by killExecution.
        if (maybeParent.isEmpty()) {
            return execution;
        }
        var parentTaskRun = maybeParent.get();
        // A killed onPause must not change its Pause, unless the whole execution is killed as nothing else would end a waiting Pause.
        if ((parentTaskRun.getState().isPaused() && execution.getState().getCurrent() != State.Type.KILLING) || parentTaskRun.getState().isTerminatedNoFail()) {
            return execution;
        }
        Execution newExecution = execution;
        if (parentTaskRun.getState().getCurrent() != State.Type.KILLED) {
            newExecution = newExecution.withTaskRun(parentTaskRun.withStateAndAttempt(State.Type.KILLED));
        }
        if (parentTaskRun.getParentTaskRunId() != null) {
            return killParentTaskruns(parentTaskRun, newExecution);
        }
        return newExecution;
    }

    /**
     * Update the labels of an execution.
     */
    public Execution updateLabels(Execution execution, List<Label> labels) {
        Execution newExecution = execution.withLabels(labels);
        eventPublisher.publishEvent(CrudEvent.of(execution, newExecution));
        return newExecution;
    }

    @Getter
    @SuperBuilder(toBuilder = true)
    public static class PurgeResult {
        @Builder.Default
        private int executionsCount = 0;

        @Builder.Default
        private int taskOutputsCount = 0;

        @Builder.Default
        private int executionOutputsCount = 0;
        @Builder.Default
        private int searchableOutputsCount = 0;

        @Builder.Default
        private int checkpointsCount = 0;

        @Builder.Default
        private int logsCount = 0;

        @Builder.Default
        private int storagesCount = 0;

        @Builder.Default
        private int metricsCount = 0;
    }

    private Set<String> removeWorkerTask(Flow flow, Execution execution, Set<String> taskRunToRestart, Map<String, String> mappingTaskRunId) throws InternalException {
        return this.workerTaskChildren(flow, execution, taskRunToRestart)
            .stream()
            .map(mappingTaskRunId::get)
            .collect(Collectors.toSet());
    }

    private Set<String> workerTaskChildren(Flow flow, Execution execution, Set<String> taskRunToRestart) throws InternalException {
        Set<String> workerTaskRunId = taskRunToRestart
            .stream()
            .filter(throwPredicate(s ->
            {
                TaskRun taskRun = execution.findTaskRunByTaskRunId(s);
                Task task = flow.findTaskByTaskIdOrNull(taskRun.getTaskId());
                return (task instanceof WorkingDirectory);
            }))
            .collect(Collectors.toSet());

        // walks the task runs rather than the graph, which does not hold the internal tasks of a WorkingDirectory
        return workerTaskRunId.stream()
            .flatMap(throwFunction(id -> execution.findAllChildren(execution.findTaskRunByTaskRunId(id)).stream()))
            .map(TaskRun::getId)
            .collect(Collectors.toSet());
    }

    private Set<String> getAncestors(Flow flow, Execution execution, TaskRun taskRun) {
        Set<String> ancestors = new HashSet<>();
        Optional<TaskRun> current = Optional.of(taskRun);
        while (current.isPresent()) {
            TaskRun child = current.get();
            ancestors.add(child.getId());
            current = execution.findTaskRunByTaskRunIdIfPresent(child.getParentTaskRunId())
                .filter(parent -> !this.isOnPauseToRunAlone(flow, child, parent));
        }
        return ancestors;
    }

    /** An onPause never changes a Pause that waits or ended without failure, so running it again must not reopen the Pause. */
    private boolean isOnPauseToRunAlone(Flow flow, TaskRun taskRun, TaskRun parent) {
        return (parent.getState().isPaused() || parent.getState().isTerminated() && !parent.getState().isFailed())
            && flow.findTaskByTaskIdOrNull(parent.getTaskId()) instanceof Pause pause
            && pause.isOnPause(taskRun);
    }

    private Map<String, String> mapTaskRunId(Execution execution, boolean keep) {
        return execution
            .getTaskRunList()
            .stream()
            .map(
                t -> new AbstractMap.SimpleEntry<>(
                    t.getId(),
                    keep ? t.getId() : IdUtils.create()
                )
            )
            .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private TaskRun mapTaskRun(
        Flow flow,
        TaskRun originalTaskRun,
        Map<String, String> mappingTaskRunId,
        String newExecutionId,
        State.Type newStateType,
        Boolean toRestart) throws InternalException {
        State alterState;
        if (Boolean.TRUE.equals(originalTaskRun.getDynamic())) {
            // dynamic task runs (task runs from dynamic worker task results) are fake task runs,
            // we cannot get their corresponding task so we blidinly translate them to the new state.
            alterState = originalTaskRun.withState(newStateType).getState();
        } else {
            Task task = flow.findTaskByTaskId(originalTaskRun.getTaskId());
            if (!task.isFlowable() || task instanceof WorkingDirectory || task instanceof LoopUntil || task instanceof Loop) {
                // The current task run is the reference task run, its default state will be newState.
                alterState = originalTaskRun.withState(newStateType).getState();
            } else if (task instanceof PausableTask && Boolean.TRUE.equals(toRestart)) {
                // a new attempt, as StatefulTask reads from the last one how the task run failed
                originalTaskRun = originalTaskRun.run();
                alterState = originalTaskRun.getState();
            } else {
                // The current task run is an ascendant of the reference task run
                alterState = originalTaskRun.withState(State.Type.RUNNING).getState();
            }
        }

        return originalTaskRun
            .forChildExecution(
                mappingTaskRunId,
                newExecutionId,
                toRestart ? alterState : null
            );
    }

    private Set<String> taskRunWithAncestors(Flow flow, Execution execution, List<TaskRun> taskRuns) {
        return taskRuns
            .stream()
            .flatMap(throwFunction(taskRun -> this.getAncestors(flow, execution, taskRun).stream()))
            .collect(Collectors.toSet());
    }

    /**
     * This method is used to retrieve previous existing execution
     *
     * @param retry The retry define in the flow of the failed execution
     * @param execution The failed execution
     * @return The next retry date, null if maxAttempt || maxDuration is reached
     */
    public Instant nextRetryDate(AbstractRetry retry, Execution execution) {
        if (retry.getMaxAttempts() != null && execution.getMetadata().getAttemptNumber() >= retry.getMaxAttempts()) {

            return null;
        }

        Instant base = execution.getState().maxDate();
        Instant originalCreatedDate = execution.getMetadata().getOriginalCreatedDate();
        Instant nextDate = retry.nextRetryDate(execution.getMetadata().getAttemptNumber(), base);

        if (retry.getMaxDuration() != null && nextDate.isAfter(originalCreatedDate.plus(retry.getMaxDuration()))) {

            return null;
        }

        return nextDate;
    }

    /**
     * Force run the execution, it must be in a non-terminal state.
     * - CREATED executions will be moved to RUNNING
     * - QUEUED executions will be unqueued
     * - PAUSED executions will be resumed
     * All other non-terminated states will be no-op.
     */
    public Execution forceRun(Execution execution, Flow flow) throws Exception {
        if (execution.getState().isTerminated()) {
            throw new IllegalArgumentException("Only non terminated executions can be forced run.");
        }

        Execution newExecution = execution;
        if (execution.getState().isCreated()) {
            newExecution = execution.withState(State.Type.RUNNING);
        }

        if (execution.getState().getCurrent() == State.Type.QUEUED) {
            newExecution = concurrencyLimitService.unqueue(execution, State.Type.RUNNING);
        }

        if (execution.getState().getCurrent() == State.Type.PAUSED) {
            // we return directly as resume already send an UPDATE event
            return resume(execution, flow, State.Type.RUNNING, null);
        }

        // for all other states, we just return the same execution,
        // it will be resent to the queue and forced re-processed.
        eventPublisher.publishEvent(CrudEvent.of(execution, newExecution));
        return newExecution;
    }

    public boolean canBeRescheduled(Execution execution) {
        return execution.getState().isCreated() && execution.getScheduleDate() != null;
    }

    public Execution reschedule(Execution execution, Instant scheduleDate) {
        if (!canBeRescheduled(execution)) {
            throw new IllegalArgumentException("Only scheduled executions that have not started can be rescheduled.");
        }

        Execution newExecution = execution.withScheduleDate(scheduleDate);
        eventPublisher.publishEvent(CrudEvent.of(execution, newExecution));
        return newExecution;
    }

    /**
     * Remove true if the execution is terminated, including afterExecution tasks if it's not a loop execution.
     */
    public boolean isTerminated(Flow flow, Execution execution) {
        if (!execution.getState().isTerminated()) {
            return false;
        }

        // only process after execution tasks if not a loop execution
        if (execution.getKind() != ExecutionKind.LOOP) {
            List<ResolvedTask> afterExecution = resolveAfterExecutionTasks(flow);
            return execution.isTerminated(afterExecution);
        } else {
            // for loop executions, if the execution is terminated, there is nothing else to check
            return true;
        }
    }

    /**
     * Resolve afterExecution tasks from a flow definition.
     */
    public List<ResolvedTask> resolveAfterExecutionTasks(Flow flow) {
        if (flow == null || flow.getAfterExecution() == null) {
            return Collections.emptyList();
        }

        return flow.getAfterExecution().stream()
            .map(ResolvedTask::of)
            .toList();
    }

    /**
     * Checks whether an execution is suspended in the BREAKPOINT state with at least one breakpoint recorded.
     */
    public static boolean isResumableFromBreakpoint(Execution execution) {
        return execution.getState().isBreakpoint() && !ListUtils.isEmpty(execution.getBreakpoints());
    }

    /**
     * Resume an execution suspended at a breakpoint.
     *
     * @throws IllegalArgumentException if the execution is not suspended in a breakpoint
     */
    public Execution resumeFromBreakpoint(Execution execution, Optional<String> breakpoints) throws QueueException {
        if (!isResumableFromBreakpoint(execution)) {
            throw new IllegalArgumentException("Execution is not suspended at a breakpoint");
        }

        // continue the execution: SUSPENDED taskrun will go back to CREATED, so the executor will send them to the WORKER
        Execution resumed = execution.withState(State.Type.RUNNING)
            .withTaskRunList(breakpointTaskRunsToCreated(execution))
            .withBreakpoints(breakpoints.map(s -> Arrays.stream(s.split(",")).map(Breakpoint::of).toList()).orElse(null));

        // the breakpoint may have been hit by a loop iteration, which is the run that actually has to move on
        for (Execution iteration : executionRepository.findLoopSubExecutions(execution.getTenantId(), execution.getId(), null)) {
            if (iteration.getState().isBreakpoint()) {
                executionCommandQueue.emit(ResumeFromBreakpoint.from(iteration, breakpoints));
            }
        }

        eventPublisher.publishEvent(CrudEvent.of(execution, resumed));
        return resumed;
    }

    /**
     * Suspend the parent of a loop iteration that stopped at a breakpoint, so the run shows where it stopped.
     * The suspension goes on up when the parent is itself a loop iteration.
     */
    public Execution suspendAtLoopBreakpoint(Execution execution) throws QueueException {
        if (execution.getKind() == ExecutionKind.LOOP) {
            loopExecutionEventQueue.emit(new LoopExecutionEvent(execution.getLoopRun(), execution.getId(), State.Type.BREAKPOINT, null, null));
        }
        return execution.withState(State.Type.BREAKPOINT);
    }

    private static List<TaskRun> breakpointTaskRunsToCreated(Execution execution) {
        return execution.getTaskRunList().stream()
            .map(taskRun -> taskRun.getState().isBreakpoint() ? taskRun.withState(State.Type.CREATED) : taskRun)
            .toList();
    }

    /**
     * Change the state of an execution.
     */
    public Execution changeState(Execution execution, State.Type newState) {
        Execution changed = execution.withState(newState);
        eventPublisher.publishEvent(CrudEvent.of(execution, changed));
        return changed;
    }

    public TaskRun validateResubmitTaskRun(Execution execution, String taskRunId, Flow flow) throws InternalException {
        if (execution.getState().isTerminated()) {
            throw new ConflictException("Cannot resubmit task run: execution '%s' is already terminated.".formatted(execution.getId()));
        }

        if (execution.getState().getCurrent() == State.Type.KILLING) {
            throw new ConflictException("Cannot resubmit task run: execution '%s' is being killed.".formatted(execution.getId()));
        }

        TaskRun taskRun = execution.findTaskRunByTaskRunIdIfPresent(taskRunId)
            .orElseThrow(
                () -> new NoSuchElementException(
                    "Cannot resubmit task run: no task run '%s' on execution '%s'.".formatted(taskRunId, execution.getId())
                )
            );

        if (State.Type.SUBMITTED != taskRun.getState().getCurrent()) {
            throw new ConflictException(
                "Cannot resubmit task run '%s': the task run is not submitted, its current state is %s.".formatted(taskRun.getId(), taskRun.getState().getCurrent())
            );
        }

        Task task = flow.findTaskByTaskId(taskRun.getTaskId());
        if (!task.isSendToWorkerTask() || !(task instanceof RunnableTask<?>)) {
            throw new ConflictException(
                "Cannot resubmit task run '%s': task '%s' is not a worker task.".formatted(taskRun.getId(), task.getId())
            );
        }

        return taskRun;
    }

    public Execution resubmitTaskRun(Execution execution, Flow flow, String taskRunId) throws InternalException {
        TaskRun taskRun = validateResubmitTaskRun(execution, taskRunId, flow);
        Execution updated = execution.withTaskRun(taskRun.withState(State.Type.CREATED));
        Logs.logTaskRun(taskRun, Level.WARN, "Task run was manually re-submitted to the Worker.");
        eventPublisher.publishEvent(CrudEvent.of(execution, updated));
        return updated;
    }

    /**
     * Unqueue queued execution.
     *
     * @see ConcurrencyLimitService#unqueue(Execution, State.Type)
     */
    public Execution unqueue(Execution execution, State.Type newState) {
        Execution unqueued = concurrencyLimitService.unqueue(execution, newState);
        eventPublisher.publishEvent(CrudEvent.of(execution, unqueued));
        return unqueued;
    }
}
