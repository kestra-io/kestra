package io.kestra.core.runners;

import java.util.List;
import java.util.Map;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.LoopRun;
import io.kestra.core.models.executions.TaskRun;

import io.micronaut.core.annotation.Nullable;

/**
 * What a worker needs to load the task outputs of an execution by itself: the task runs that existed when the task was
 * submitted, without their outputs.
 *
 * @param parent the execution running the Loop this execution is an iteration of
 */
public record TaskOutputsReference(
    @Nullable String tenantId,
    String namespace,
    String flowId,
    String executionId,
    List<Run> taskRuns,
    @Nullable TaskOutputsReference parent) {

    /**
     * @param outputs the outputs a pre 2.0 execution holds in its task run, null when they are stored apart
     */
    public record Run(String id, String taskId, @Nullable String parentTaskRunId, @Nullable String value, @Nullable Integer iteration, @Nullable Map<String, Object> outputs) {
    }

    @SuppressWarnings("deprecation")
    public static TaskOutputsReference of(Execution execution) {
        return new TaskOutputsReference(
            execution.getTenantId(),
            execution.getNamespace(),
            execution.getFlowId(),
            execution.getId(),
            execution.getTaskRunList().stream()
                .map(taskRun -> new Run(taskRun.getId(), taskRun.getTaskId(), taskRun.getParentTaskRunId(), taskRun.getValue(), taskRun.getIteration(), taskRun.getOutputs()))
                .toList(),
            execution.getLoopRun() == null || execution.getLoopRun().parent() == null || execution.getLoopRun().parent().getTaskRunList() == null
                ? null
                : of(execution.getLoopRun().parent())
        );
    }

    /**
     * Rebuilds an execution holding only what is needed to load and merge its task outputs.
     */
    @SuppressWarnings("deprecation")
    public Execution toExecution() {
        return Execution.builder()
            .tenantId(tenantId)
            .namespace(namespace)
            .flowId(flowId)
            .id(executionId)
            .taskRunList(
                taskRuns.stream()
                    .map(
                        run -> TaskRun.builder()
                            .tenantId(tenantId)
                            .namespace(namespace)
                            .flowId(flowId)
                            .executionId(executionId)
                            .id(run.id())
                            .taskId(run.taskId())
                            .parentTaskRunId(run.parentTaskRunId())
                            .value(run.value())
                            .iteration(run.iteration())
                            .outputs(run.outputs())
                            .build()
                    )
                    .toList()
            )
            .loopRun(parent == null ? null : new LoopRun(parent.toExecution(), null, null, 0, null, null, List.of(), false))
            .build();
    }
}
