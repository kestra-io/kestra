package io.kestra.executor.handler;

import java.util.Optional;

import io.kestra.core.exceptions.FlowNotFoundException;
import io.kestra.core.exceptions.InternalException;
import io.kestra.core.killswitch.EvaluationType;
import io.kestra.core.killswitch.KillSwitchService;
import io.kestra.core.metrics.MetricRegistry;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.State;
import io.kestra.core.runners.*;
import io.kestra.core.services.ExecutionService;
import io.kestra.core.services.TaskOutputService;
import io.kestra.executor.ExecutionStateStore;
import io.kestra.executor.ExecutorContext;
import io.kestra.executor.ExecutorMessageHandler;
import io.kestra.executor.ExecutorService;
import io.kestra.executor.KillSwitchActionService;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

@Singleton
@Slf4j
public class SubflowExecutionResultMessageHandler implements ExecutorMessageHandler<SubflowExecutionResult> {
    private final ExecutorService executorService;
    private final MetricRegistry metricRegistry;
    private final ExecutionService executionService;

    private final ExecutionStateStore executionStateStore;

    private final TaskOutputService taskOutputService;

    private final KillSwitchService killSwitchService;
    private final KillSwitchActionService killSwitchActionService;

    @Inject
    public SubflowExecutionResultMessageHandler(
        ExecutorService executorService,
        MetricRegistry metricRegistry,
        ExecutionService executionService,
        ExecutionStateStore executionStateStore,
        TaskOutputService taskOutputService,
        KillSwitchService killSwitchService,
        KillSwitchActionService killSwitchActionService) {
        this.executorService = executorService;
        this.metricRegistry = metricRegistry;
        this.executionService = executionService;
        this.executionStateStore = executionStateStore;
        this.taskOutputService = taskOutputService;
        this.killSwitchService = killSwitchService;
        this.killSwitchActionService = killSwitchActionService;
    }

    @Override
    public Optional<ExecutorContext> handle(SubflowExecutionResult message) {
        if (killSwitchService.evaluate(message.getExecutionId()) != EvaluationType.PASS) {
            log.warn("Ignoring subflow execution result for child execution {} as there is a kill switch in it", message.getExecutionId());
            return Optional.empty();
        }
        EvaluationType parentEvaluation = killSwitchService.evaluate(message.getParentTaskRun());
        if (parentEvaluation != EvaluationType.PASS) {
            String parentExecutionId = message.getParentTaskRun().getExecutionId();
            log.warn("Ignoring subflow execution result for parent execution {} as there is a kill switch in it", parentExecutionId);
            return killSwitchActionService.handleIfKillSwitched(parentEvaluation, parentExecutionId, killing ->
            {
                ExecutorContext joined = join(killing, message);
                return joined != null ? joined : killing;
            });
        }

        if (log.isDebugEnabled()) {
            executorService.log(log, true, message);
        }

        return executionStateStore.lock(message.getParentTaskRun().getExecutionId(), execution -> join(new ExecutorContext(execution), message));
    }

    private ExecutorContext join(ExecutorContext current, SubflowExecutionResult message) {
        Execution execution = current.getExecution();
        if (execution.hasTaskRunJoinable(message.getParentTaskRun())) {
            try {
                TaskRun taskRun = message.getParentTaskRun();
                taskOutputService.saveOutputs(taskRun, message.getOutputs());

                Execution newExecution = execution.withTaskRun(taskRun);

                // If the worker task result is killed, we must check if it has a parents to also kill them if not already done.
                // Running flowable tasks that have child tasks running in the worker will be killed thanks to that.
                if (taskRun.getState().getCurrent() == State.Type.KILLED && taskRun.getParentTaskRunId() != null) {
                    newExecution = executionService.killParentTaskruns(taskRun, newExecution);
                }

                current = current.withExecution(newExecution, "joinSubflowExecutionResult");

                // send metrics on parent taskRun terminated
                if (taskRun.getState().isTerminated()) {
                    metricRegistry
                        .counter(MetricRegistry.METRIC_EXECUTOR_TASKRUN_ENDED_COUNT, MetricRegistry.METRIC_EXECUTOR_TASKRUN_ENDED_COUNT_DESCRIPTION, metricRegistry.tags(message))
                        .increment();

                    metricRegistry
                        .timer(MetricRegistry.METRIC_EXECUTOR_TASKRUN_ENDED_DURATION, MetricRegistry.METRIC_EXECUTOR_TASKRUN_ENDED_DURATION_DESCRIPTION, metricRegistry.tags(message))
                        .record(taskRun.getState().getDurationOrComputeIt());

                    log.trace("TaskRun terminated: {}", taskRun);
                }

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
    }
}
