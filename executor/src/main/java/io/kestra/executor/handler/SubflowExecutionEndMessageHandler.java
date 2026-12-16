package io.kestra.executor.handler;

import java.util.Optional;

import io.kestra.core.exceptions.FlowNotFoundException;
import io.kestra.core.exceptions.InternalException;
import io.kestra.core.killswitch.EvaluationType;
import io.kestra.core.killswitch.KillSwitchService;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.FlowInterface;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.tasks.ExecutableTask;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.runners.*;
import io.kestra.core.runners.SubflowExecutionEnd;
import io.kestra.executor.*;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

@Singleton
@Slf4j
public class SubflowExecutionEndMessageHandler implements ExecutorMessageHandler<SubflowExecutionEnd> {
    private final ExecutorService executorService;
    private final ExecutionStateStore executionStateStore;
    private final FlowMetaStoreInterface flowMetaStore;
    private final RunContextFactory runContextFactory;
    private final DispatchQueueInterface<SubflowExecutionResult> subflowExecutionResultQueue;
    private final KillSwitchService killSwitchService;
    private final KillSwitchActionService killSwitchActionService;

    @Inject
    public SubflowExecutionEndMessageHandler(
        ExecutorService executorService,
        ExecutionStateStore executionStateStore,
        FlowMetaStoreInterface flowMetaStore,
        RunContextFactory runContextFactory,
        DispatchQueueInterface<SubflowExecutionResult> subflowExecutionResultQueue,
        KillSwitchService killSwitchService,
        KillSwitchActionService killSwitchActionService) {
        this.executorService = executorService;
        this.executionStateStore = executionStateStore;
        this.flowMetaStore = flowMetaStore;
        this.runContextFactory = runContextFactory;
        this.subflowExecutionResultQueue = subflowExecutionResultQueue;
        this.killSwitchService = killSwitchService;
        this.killSwitchActionService = killSwitchActionService;
    }

    @Override
    public Optional<ExecutorContext> handle(SubflowExecutionEnd message) {
        if (killSwitchService.evaluate(message.childExecution()) != EvaluationType.PASS) {
            log.warn("Ignoring subflow execution end for child execution {} as there is a kill switch in it", message.childExecution().getId());
            return Optional.empty();
        }
        EvaluationType parentEvaluation = killSwitchService.evaluate(message.parentExecutionId());
        if (parentEvaluation != EvaluationType.PASS) {
            log.warn("Ignoring subflow execution end for parent execution {} as there is a kill switch in it", message.parentExecutionId());
            return killSwitchActionService.handleIfKillSwitched(parentEvaluation, message.parentExecutionId());
        }

        if (log.isDebugEnabled()) {
            executorService.log(log, true, message);
        }

        return executionStateStore.lock(message.parentExecutionId(), execution ->
        {
            try {
                FlowWithSource flow = flowMetaStore.findByExecutionForRuntime(execution).orElseThrow(() -> new FlowNotFoundException(execution));
                ExecutableTask<?> executableTask = (ExecutableTask<?>) flow.findTaskByTaskId(message.taskId());
                if (!executableTask.waitForExecution()) {
                    return null;
                }

                TaskRun taskRun = execution.findTaskRunByTaskRunId(message.taskRunId()).withState(message.state());
                FlowInterface childFlow = flowMetaStore.findByExecution(message.childExecution()).orElseThrow();
                RunContext runContext = runContextFactory.of(
                    childFlow,
                    (Task) executableTask,
                    message.childExecution(),
                    taskRun
                );

                SubflowExecutionResult subflowExecutionResult = ExecutableUtils
                    .subflowExecutionResultFromChildExecution(runContext, childFlow, message.childExecution(), executableTask, taskRun);
                if (subflowExecutionResult != null) {
                    try {
                        this.subflowExecutionResultQueue.emit(subflowExecutionResult);
                    } catch (QueueException ex) {
                        log.error("Unable to emit the subflow execution result", ex);
                    }
                }
            } catch (InternalException | FlowNotFoundException e) {
                log.error("Unable to process the subflow execution end", e);
            }
            return null;
        });
    }
}
