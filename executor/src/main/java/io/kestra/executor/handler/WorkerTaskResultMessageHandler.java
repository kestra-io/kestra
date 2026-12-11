package io.kestra.executor.handler;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import com.google.common.base.Suppliers;

import io.kestra.core.exceptions.FlowNotFoundException;
import io.kestra.core.exceptions.InternalException;
import io.kestra.core.exceptions.KestraRuntimeException;
import io.kestra.core.killswitch.EvaluationType;
import io.kestra.core.killswitch.KillSwitchService;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.queues.QueueException;
import io.kestra.core.runners.FlowMetaStoreInterface;
import io.kestra.core.runners.WorkerTaskResult;
import io.kestra.executor.ExecutionStateStore;
import io.kestra.executor.ExecutorContext;
import io.kestra.executor.ExecutorMessageHandler;
import io.kestra.executor.ExecutorService;
import io.kestra.executor.KillSwitchActionService;
import io.kestra.executor.events.EventPublisher;
import io.kestra.plugin.core.event.Emit;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

@Singleton
@Slf4j
public class WorkerTaskResultMessageHandler implements ExecutorMessageHandler<WorkerTaskResult> {
    private final ExecutionStateStore executionStateStore;

    private final ExecutorService executorService;

    private final FlowMetaStoreInterface flowMetaStore;

    private final KillSwitchService killSwitchService;
    private final KillSwitchActionService killSwitchActionService;

    private final List<WorkerTaskResultListener> workerTaskResultListeners;

    private final EventPublisher eventPublisher;

    @Inject
    public WorkerTaskResultMessageHandler(
        ExecutionStateStore executionStateStore,
        ExecutorService executorService,
        FlowMetaStoreInterface flowMetaStore,
        KillSwitchService killSwitchService,
        KillSwitchActionService killSwitchActionService,
        List<WorkerTaskResultListener> workerTaskResultListeners,
        EventPublisher eventPublisher) {
        this.executionStateStore = executionStateStore;
        this.executorService = executorService;
        this.flowMetaStore = flowMetaStore;
        this.killSwitchService = killSwitchService;
        this.killSwitchActionService = killSwitchActionService;
        this.workerTaskResultListeners = workerTaskResultListeners;
        this.eventPublisher = eventPublisher;
    }

    @Override
    public Optional<ExecutorContext> handle(WorkerTaskResult message) {
        EvaluationType evaluationType = killSwitchService.evaluate(message.getTaskRun());
        if (evaluationType != EvaluationType.PASS) {
            var execution = executionStateStore.findByIdWithoutAcl(message.getTaskRun().getExecutionId());
            if (execution != null && evaluationType.isKillSwitched(execution)) {
                return killSwitchActionService.handle(evaluationType, execution.getTenantId(), execution.getId());
            }
        }

        if (log.isDebugEnabled()) {
            executorService.log(log, true, message);
        }

        Optional<ExecutorContext> result = executionStateStore.lock(message.getTaskRun().getExecutionId(), execution ->
        {
            ExecutorContext current = new ExecutorContext(execution);

            if (execution.hasTaskRunJoinable(message.getTaskRun())) {
                Supplier<FlowWithSource> flow = Suppliers.memoize(
                    () -> flowMetaStore.findByExecutionForRuntime(execution).orElseThrow(() -> new FlowNotFoundException(execution))
                );
                try {
                    // process worker task result
                    executorService.addWorkerTaskResult(current, flow, message);
                    publishEmittedEvents(flow, execution, message);
                    // join worker result
                    return current;
                } catch (InternalException e) {
                    return executorService.handleFailedExecutionFromExecutor(current, e);
                } catch (FlowNotFoundException e) {
                    // avoid infinite for FlowNotFoundException
                    if (!current.getExecution().getState().getCurrent().isFailed()) {
                        return executorService.handleFailedExecutionFromExecutor(current, e);
                    }
                }
            }

            return null;
        });

        // a present result means the taskrun was joined here (redeliveries come back empty): notify listeners once
        if (result.isPresent()) {
            notifyJoined(message, result.get().getExecution());
        }

        return result;
    }

    private void publishEmittedEvents(Supplier<FlowWithSource> flow, Execution execution, WorkerTaskResult message) {
        if (message.getOutputs() == null || !message.getOutputs().containsKey(Emit.Output.EVENTS)) {
            return;
        }

        try {
            eventPublisher.publish(eventPublisher.toEmittedEvents(flow.get(), execution, message));
        } catch (QueueException e) {
            throw new KestraRuntimeException(
                "Cannot publish the events emitted by task run '%s' of execution '%s'.".formatted(message.getTaskRun().getId(), execution.getId()),
                e
            );
        }
    }

    private void notifyJoined(WorkerTaskResult message, Execution execution) {
        for (WorkerTaskResultListener listener : workerTaskResultListeners) {
            try {
                listener.onJoined(message, execution);
            } catch (Exception e) {
                log.error("Worker task result listener {} failed", listener.getClass().getName(), e);
            }
        }
    }
}
