package io.kestra.executor.handler;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import org.slf4j.event.Level;

import io.kestra.core.async.AsyncOperationProcessedEvent;
import io.kestra.core.async.AsyncOperationService;
import io.kestra.core.events.Actor;
import io.kestra.core.exceptions.FlowNotFoundException;
import io.kestra.core.exceptions.InternalException;
import io.kestra.core.executor.command.*;
import io.kestra.core.killswitch.EvaluationType;
import io.kestra.core.killswitch.KillSwitchService;
import io.kestra.core.models.Label;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.flows.check.Check;
import io.kestra.core.queues.QueueException;
import io.kestra.core.runners.ExecutionDelay;
import io.kestra.core.runners.ExecutionEvent;
import io.kestra.core.runners.ExecutionEventType;
import io.kestra.core.runners.FlowMetaStoreInterface;
import io.kestra.core.runners.ProcessedFlow;
import io.kestra.core.scheduler.events.TriggerExecutionDeleted;
import io.kestra.core.scheduler.queue.TriggerEventQueue;
import io.kestra.core.services.ExecutionOutputService;
import io.kestra.core.services.ExecutionService;
import io.kestra.core.services.FlowService;
import io.kestra.core.services.TaskOutputService;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.Logs;
import io.kestra.core.utils.MapUtils;
import io.kestra.executor.ExecutionDelayStateStore;
import io.kestra.executor.ExecutionStateStore;
import io.kestra.executor.ExecutorContext;
import io.kestra.executor.ExecutorMessageHandler;
import io.kestra.executor.KillSwitchActionService;

import io.micronaut.core.propagation.PropagatedContext;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

@Singleton
@Slf4j
public class ExecutionCommandMessageHandler implements ExecutorMessageHandler<ExecutionCommand> {
    private final ExecutionService executionService;
    private final ExecutionStateStore executionStateStore;
    private final ExecutionDelayStateStore executionDelayStateStore;
    private final FlowMetaStoreInterface flowMetaStore;
    private final FlowService flowService;
    private final TaskOutputService taskOutputService;
    private final ExecutionOutputService executionOutputService;
    private final AsyncOperationService asyncOperationService;
    private final ExecutionEventMessageHandler executionEventMessageHandler;
    private final KillSwitchService killSwitchService;
    private final KillSwitchActionService killSwitchActionService;
    private final TriggerEventQueue triggerEventQueue;

    @Inject
    public ExecutionCommandMessageHandler(
        ExecutionService executionService,
        ExecutionStateStore executionStateStore,
        ExecutionDelayStateStore executionDelayStateStore,
        FlowMetaStoreInterface flowMetaStore,
        FlowService flowService,
        TaskOutputService taskOutputService,
        ExecutionOutputService executionOutputService,
        AsyncOperationService asyncOperationService,
        ExecutionEventMessageHandler executionEventMessageHandler,
        KillSwitchService killSwitchService,
        KillSwitchActionService killSwitchActionService,
        TriggerEventQueue triggerEventQueue) {
        this.executionService = executionService;
        this.executionStateStore = executionStateStore;
        this.executionDelayStateStore = executionDelayStateStore;
        this.flowMetaStore = flowMetaStore;
        this.flowService = flowService;
        this.taskOutputService = taskOutputService;
        this.executionOutputService = executionOutputService;
        this.asyncOperationService = asyncOperationService;
        this.executionEventMessageHandler = executionEventMessageHandler;
        this.killSwitchService = killSwitchService;
        this.killSwitchActionService = killSwitchActionService;
        this.triggerEventQueue = triggerEventQueue;
    }

    @Override
    public Optional<ExecutorContext> handle(ExecutionCommand message) {
        // Create and Replay bootstrap a new execution — they cannot go through executionStateStore.lock()
        // because the execution doesn't exist yet. All other commands mutate an existing execution via lock.
        if (message instanceof Create createCommand) {
            return handleCreate(createCommand);
        }
        if (message instanceof Replay replayCommand) {
            return handleReplay(replayCommand);
        }

        // For existing executions, check kill switch before taking the lock.
        EvaluationType evaluationType = killSwitchService.evaluate(message);
        if (evaluationType != EvaluationType.PASS) {
            var execution = executionStateStore.findByIdWithoutAcl(message.executionId());
            if (execution != null && evaluationType.isKillSwitched(execution)) {
                if (alreadyDispatched(message, execution)) {
                    asyncOperationService.emitProcessedIfAsync(message, message.tenantId(), message.executionId(), AsyncOperationProcessedEvent.Outcome.SUCCEEDED, null);
                    return Optional.empty();
                }
                var result = killSwitchActionService.handle(evaluationType, execution.getTenantId(), execution.getId());
                asyncOperationService.emitProcessedIfAsync(
                    message, message.tenantId(), message.executionId(), AsyncOperationProcessedEvent.Outcome.FAILED,
                    "A kill switch blocked the command for execution '%s' (%s).".formatted(message.executionId(), evaluationType)
                );
                return result;
            }
        }

        AtomicBoolean lockCallbackInvoked = new AtomicBoolean();
        AtomicReference<ExecutionEventMessageHandler.PreparedWorkerTaskResubmit> preparedResubmit = new AtomicReference<>();
        AtomicReference<AsyncOperationProcessedEvent.Outcome> outcome = new AtomicReference<>(AsyncOperationProcessedEvent.Outcome.SUCCEEDED);
        AtomicReference<String> error = new AtomicReference<>();
        Optional<ExecutorContext> result;
        try {
            result = executionStateStore.lock(message.executionId(), execution ->
            {
                lockCallbackInvoked.set(true);
                try (PropagatedContext.Scope _ = Actor.propagate(message.actor())) {
                    if (alreadyDispatched(message, execution)) {
                        return null;
                    }
                    var flow = flowMetaStore.findByExecutionForRuntime(execution).orElseThrow(() -> new FlowNotFoundException(execution));
                    var executorContext = new ExecutorContext(execution, flow);
                    var newExecution = switch (message) {
                        case ResubmitTaskRun resubmitCommand -> {
                            var prepared = executionEventMessageHandler.prepareResubmitWorkerTask(flow, execution, resubmitCommand.taskRunId(), resubmitCommand.eventId());
                            preparedResubmit.set(prepared);
                            yield prepared.execution();
                        }
                        case Restart restartCommand -> {
                            // an existing execution cannot be created as failed, so any failing check refuses the restart
                            List<Check> failed = failedChecks(flow, execution);
                            if (!Check.Behavior.CREATE_EXECUTION.equals(Check.resolveBehavior(failed))) {
                                throw checksFailure(failed);
                            }
                            yield executionService.restart(execution, executorContext.getFlow(), restartCommand.revision(), true);
                        }
                        case Pause ignored ->
                            executionService.pause(execution);
                        case Unqueue unqueueCommand ->
                            executionService.unqueue(execution, unqueueCommand.state());
                        case Reschedule rescheduleCommand ->
                            reschedule(execution, rescheduleCommand);
                        case ForceRun ignored ->
                            executionService.forceRun(execution, executorContext.getFlow());
                        case RestartWorkingDirectory restartWorkingDirectoryCommand ->
                            executionService
                                .restartWorkingDirectory(execution, flow, restartWorkingDirectoryCommand.workingDirectoryTaskRunId(), restartWorkingDirectoryCommand.lostTaskRunId())
                                .orElse(null);
                        case ChangeTaskRunState changeTaskRunStateCommand ->
                            executionService.changeTaskRunState(execution, flow, changeTaskRunStateCommand.taskRunId(), changeTaskRunStateCommand.state());
                        case UpdateLabels updateLabels ->
                            executionService.updateLabels(execution, updateLabels.labels());
                        case UpdateStatus updateStatusCommand ->
                            executionService.changeState(execution, updateStatusCommand.state());
                        case ResumeFromBreakpoint resumeFromBreakpointCommand ->
                            executionService.resumeFromBreakpoint(execution, resumeFromBreakpointCommand.breakpoints());
                        case Resume resumeCommand when resumeCommand.decision() != null ->
                            executionService.decide(execution, flow, resumeCommand.taskRunId(), resumeCommand.decision(), resumeCommand.resumeInputs(), resumeCommand.resumed(), true);
                        case Resume resumeCommand when resumeCommand.taskRunId() != null ->
                            executionService.cancelApproval(execution, flow, resumeCommand.taskRunId(), resumeCommand.resumed(), resumeCommand.bulk());
                        case Resume resumeCommand ->
                            executionService.resume(execution, flow, State.Type.RUNNING, resumeCommand.resumeInputs(), resumeCommand.resumed());
                        case ExecutionCommand.Invalid ignored -> {
                            log.error("Invalid command for execution {}: ignoring command with eventId {}", message.executionId(), message.eventId());
                            yield null;
                        }
                        default -> throw new IllegalStateException("Unexpected value: " + message); // should never happen, would be a bug
                    };
                    if (newExecution == null) {
                        return null;
                    }

                    return executorContext.withExecution(migrateOutputs(flow, newExecution), "ExecutionCommandMessageHandler");
                } catch (Exception e) {
                    log.error("Unable to process event for execution {}: ignoring {} command with eventId {}", message.executionId(), message.getClass().getSimpleName(), message.eventId(), e);
                    outcome.set(AsyncOperationProcessedEvent.Outcome.FAILED);
                    error.set(e.getMessage());
                    return null;
                }
            });
        } catch (RuntimeException e) {
            log.error("Unable to lock execution {} while processing {} command with eventId {}", message.executionId(), message.getClass().getSimpleName(), message.eventId(), e);
            throw e;
        }

        if (!lockCallbackInvoked.get()) {
            outcome.set(AsyncOperationProcessedEvent.Outcome.FAILED);
            error.set("Execution '%s' was not found.".formatted(message.executionId()));
        } else if (message instanceof ResubmitTaskRun command && result.isPresent() && preparedResubmit.get() != null) {
            return dispatchResubmit(command, preparedResubmit.get(), result.get());
        }
        asyncOperationService.emitProcessedIfAsync(message, message.tenantId(), message.executionId(), outcome.get(), error.get());

        return result;
    }

    private static boolean alreadyDispatched(ExecutionCommand message, Execution execution) {
        return message instanceof ResubmitTaskRun command && execution.findTaskRunByTaskRunIdIfPresent(command.taskRunId())
            .filter(taskRun -> taskRun.hasDispatchedResubmit(command.eventId())).isPresent();
    }

    private Optional<ExecutorContext> dispatchResubmit(
        ResubmitTaskRun command,
        ExecutionEventMessageHandler.PreparedWorkerTaskResubmit prepared,
        ExecutorContext committed) {
        try (PropagatedContext.Scope _ = Actor.propagate(command.actor())) {
            try {
                executionEventMessageHandler.emitResubmittedWorkerTask(prepared);
            } catch (QueueException | RuntimeException e) {
                log.error("Unable to resubmit task run {} for execution {}", command.taskRunId(), command.executionId(), e);
                finishResubmit(command, prepared.taskRun(), false);
                asyncOperationService.emitProcessedIfAsync(command, command.tenantId(), command.executionId(), AsyncOperationProcessedEvent.Outcome.FAILED, e.getMessage());
                return Optional.empty();
            }

            var result = finishResubmit(command, prepared.taskRun(), true);
            try {
                executionService.publishTaskRunResubmitted(prepared.original(), committed.getExecution());
            } catch (RuntimeException e) {
                log.warn("Unable to publish the update for resubmitted task run {}", command.taskRunId(), e);
            }
            asyncOperationService.emitProcessedIfAsync(command, command.tenantId(), command.executionId(), AsyncOperationProcessedEvent.Outcome.SUCCEEDED, null);
            return result.filter(ExecutorContext::isExecutionUpdated).map(context -> context.withFlow(committed.getFlow()));
        }
    }

    private Optional<ExecutorContext> finishResubmit(ResubmitTaskRun command, TaskRun original, boolean dispatched) {
        return executionStateStore.lock(command.executionId(), execution ->
        {
            var taskRun = execution.findTaskRunByTaskRunIdIfPresent(command.taskRunId()).orElse(null);
            if (taskRun == null || taskRun.hasDispatchedResubmit(command.eventId())) {
                return null;
            }
            // A worker result or another resubmission may have overtaken this dispatch.
            boolean current = command.eventId().equals(taskRun.getPendingResubmitEventId());
            if (!dispatched && !current) {
                return null;
            }
            TaskRun updated;
            if (dispatched) {
                updated = taskRun.withDispatchedResubmit(command.eventId());
            } else {
                var previous = original.getPendingResubmitEventId() == null ? original.getResubmitted() : null;
                updated = taskRun.withPendingResubmitEventId(null).withResubmitted(previous);
            }
            try {
                var finished = execution.withTaskRun(updated);
                return current ? new ExecutorContext(execution).withExecution(finished, "finishResubmit") : new ExecutorContext(finished);
            } catch (InternalException e) {
                throw new IllegalStateException("Cannot update resubmission of task run '%s'.".formatted(command.taskRunId()), e);
            }
        });
    }

    private List<Check> failedChecks(Flow flow, Execution execution) {
        return flowService.getFailedChecks(flow, MapUtils.emptyOnNull(execution.getInputs()));
    }

    private static IllegalStateException checksFailure(List<Check> failed) {
        return new IllegalStateException(
            "Flow execution blocked: one or more condition checks evaluated to false. Failed checks: %s."
                .formatted(failed.stream().map(Check::getMessage).collect(Collectors.joining(", ")))
        );
    }

    private Execution reschedule(Execution execution, Reschedule command) {
        if (!executionService.canBeRescheduled(execution)) {
            throw new IllegalStateException("Cannot reschedule execution '%s': it has already started or was never scheduled.".formatted(execution.getId()));
        }

        var executionDelay = ExecutionDelay.builder()
            .executionId(execution.getId())
            .date(command.scheduleDate())
            .state(State.Type.CREATED)
            .delayType(ExecutionDelay.DelayType.RESUME_FLOW)
            .build();
        if (!executionDelayStateStore.saveUnlessProcessing(executionDelay)) {
            throw new IllegalStateException("Cannot reschedule execution '%s': its scheduled start is being processed.".formatted(execution.getId()));
        }

        return executionService.reschedule(execution, command.scheduleDate());
    }

    private Optional<ExecutorContext> handleCreate(Create command) {
        AsyncOperationProcessedEvent.Outcome outcome = AsyncOperationProcessedEvent.Outcome.SUCCEEDED;
        String error = null;
        try {
            var processedFlow = flowMetaStore
                .findByIdForRuntime(command.tenantId(), command.namespace(), command.flowId(), Optional.ofNullable(command.flowRevision()))
                .orElseThrow(() -> new FlowNotFoundException(command.executionFullId(), command.flowRevision()));

            var newExecution = executionService.create(command, processedFlow);

            var persisted = persistNewExecutionWithKillSwitch(newExecution);
            if (persisted.isEmpty()) {
                return Optional.empty();
            }
            newExecution = persisted.get();

            // A terminal execution (e.g. a trigger that failed to render its inputs) needs no
            // further processing by the executor — it is already in its final state.
            if (newExecution.getState().isTerminated()) {
                return Optional.of(new ExecutorContext(newExecution)); // short-circuit execution processing
            }

            var eventType = newExecution.getState().isCreated() ? ExecutionEventType.CREATED : ExecutionEventType.UPDATED;
            return executionEventMessageHandler.handle(new ExecutionEvent(newExecution, eventType));
        } catch (Exception e) {
            log.error(
                "Unable to process Create command for execution {}: ignoring command with eventId {}",
                command.executionId(), command.eventId(), e
            );
            releaseTriggerLockIfNeverCreated(command);
            outcome = AsyncOperationProcessedEvent.Outcome.FAILED;
            error = e.getMessage();
            return Optional.empty();
        } finally {
            asyncOperationService.emitProcessedIfAsync(command, command.tenantId(), command.executionId(), outcome, error);
        }
    }

    /**
     * A redelivered command may fail after an earlier delivery created the execution, whose termination then releases the lock.
     */
    private void releaseTriggerLockIfNeverCreated(Create command) {
        TriggerExecutionDeleted.of(command).ifPresent(event ->
        {
            try {
                if (executionStateStore.findByIdWithoutAcl(command.executionId()) == null) {
                    triggerEventQueue.send(event);
                }
            } catch (RuntimeException e) {
                Logs.logTrigger(event.id(), Level.ERROR, "Unable to release the lock held by execution '{}', which was never created", command.executionId(), e);
            }
        });
    }

    private Optional<ExecutorContext> handleReplay(Replay command) {
        AsyncOperationProcessedEvent.Outcome outcome = AsyncOperationProcessedEvent.Outcome.SUCCEEDED;
        String error = null;
        try {
            var raw = executionStateStore.findByIdWithoutAcl(command.sourceExecutionId());
            if (raw == null) {
                throw new IllegalStateException("Source execution not found: " + command.sourceExecutionId());
            }

            // Apply inputs override if the controller merged new inputs before emitting the command
            final var sourceExecution = command.inputs() != null ? raw.withInputs(command.inputs()) : raw;

            FlowWithSource flow;
            if (command.revision() != null) {
                flow = flowMetaStore
                    .findByIdForRuntime(command.tenantId(), command.namespace(), command.flowId(), Optional.of(command.revision()))
                    .map(ProcessedFlow::flow)
                    .orElseThrow(() -> new FlowNotFoundException(sourceExecution));
            } else {
                flow = flowMetaStore
                    .findByExecutionForRuntime(sourceExecution)
                    .orElseThrow(() -> new FlowNotFoundException(sourceExecution));
            }

            List<Check> failedChecks = failedChecks(flow, sourceExecution);
            Check.Behavior checksBehavior = Check.resolveBehavior(failedChecks);
            if (Check.Behavior.BLOCK_EXECUTION.equals(checksBehavior)) {
                throw checksFailure(failedChecks);
            }

            Execution newExecution;
            try (PropagatedContext.Scope _ = Actor.propagate(command.actor())) {
                newExecution = executionService.replay(
                    sourceExecution,
                    flow,
                    command.taskRunId(),
                    command.revision(),
                    Optional.ofNullable(command.breakpoints()),
                    true,
                    command.executionId(),
                    MapUtils.emptyOnNull(command.outputOverrides())
                );
            }

            if (Check.Behavior.FAIL_EXECUTION.equals(checksBehavior)) {
                Logs.logExecution(newExecution, log, Level.WARN, "Flow execution failed because one or more condition checks evaluated to false.");
                newExecution = newExecution.withState(State.Type.FAILED);
            }

            var persisted = persistNewExecutionWithKillSwitch(newExecution);
            if (persisted.isEmpty()) {
                return Optional.empty();
            }
            newExecution = persisted.get();

            // A terminal execution (e.g. killed or cancelled by the kill switch) needs no further
            // processing by the executor — it is already in its final state.
            if (newExecution.getState().isTerminated()) {
                return Optional.of(new ExecutorContext(newExecution)); // short-circuit execution processing
            }

            return executionEventMessageHandler.handle(new ExecutionEvent(newExecution, ExecutionEventType.CREATED));
        } catch (Exception e) {
            log.error(
                "Unable to process Replay command for new execution {}: ignoring command with eventId {}",
                command.executionId(), command.eventId(), e
            );
            outcome = AsyncOperationProcessedEvent.Outcome.FAILED;
            error = e.getMessage();
            return Optional.empty();
        } finally {
            asyncOperationService.emitProcessedIfAsync(command, command.tenantId(), command.executionId(), outcome, error);
        }
    }

    /**
     * Evaluates the kill switch on a brand-new (not yet persisted) execution and writes it to the state
     * store in the appropriate terminal state if kill-switched.
     *
     * <p>
     * A brand-new execution has no running tasks, so it can be written directly in a terminal state
     * without going through the KILLING intermediate state or the kill queue.
     * </p>
     *
     * @return {@code Optional.of(execution)} if the execution should proceed to normal processing;
     *         {@code Optional.empty()} if it was kill-switched IGNORE.
     */
    private Optional<Execution> persistNewExecutionWithKillSwitch(Execution execution) {
        EvaluationType evaluationType = killSwitchService.evaluate(execution);
        if (evaluationType == EvaluationType.IGNORE) {
            log.warn("Kill switch active (IGNORE): ignoring execution {}", execution.getId());
            executionStateStore.create(execution.addLabel(new Label(Label.KILL_SWITCH, "ignored")));
            return Optional.empty(); // short-circuit execution processing
        }

        // KILL and CANCEL should still reach toExecution so terminal steps are done
        Execution newExecution;
        if (evaluationType == EvaluationType.KILL) {
            log.warn("Kill switch active (KILL): killing execution {}", execution.getId());
            newExecution = execution.withState(State.Type.KILLED).addLabel(new Label(Label.KILL_SWITCH, "killed"));
        } else if (evaluationType == EvaluationType.CANCEL) {
            log.warn("Kill switch active (CANCEL): cancelling execution {}", execution.getId());
            newExecution = execution.withState(State.Type.CANCELLED).addLabel(new Label(Label.KILL_SWITCH, "cancelled"));
        } else {
            newExecution = execution;
        }

        executionStateStore.create(newExecution);
        return Optional.of(newExecution);
    }

    /**
     * Pre-2.0 backward compatibility: if the execution or one of its task runs carries inline outputs (deprecated
     * {@code outputs} fields), persist them into the output repositories so the rest of the executor can work
     * uniformly with the modern storage.
     */
    @SuppressWarnings("deprecation")
    private Execution migrateOutputs(Flow flow, Execution execution) throws InternalException {
        if (execution.getOutputs() != null) {
            executionOutputService.saveOutputs(log, flow, execution, execution.getOutputs());
            execution = execution.withOutputs(null);
        }

        if (ListUtils.isEmpty(execution.getTaskRunList())) {
            return execution;
        }

        for (TaskRun taskRun : execution.getTaskRunList()) {
            if (taskRun.getOutputs() != null) {
                taskOutputService.saveOutputs(taskRun, taskRun.getOutputs());
                execution = execution.withTaskRun(taskRun.clearOutputs());
            }
        }
        return execution;
    }
}
