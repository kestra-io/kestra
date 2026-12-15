package io.kestra.webserver.models.api;

import java.util.List;

import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.executions.TaskRunAttempt;
import io.kestra.core.models.flows.State;

import jakarta.validation.constraints.NotNull;

public record ApiTaskRun(@NotNull String id,
    @NotNull String taskId,
    String parentTaskRunId,
    String value,
    List<TaskRunAttempt> attempts,
    @NotNull State state,
    Integer iteration,
    Boolean dynamic,
    Boolean forceExecution,
    Boolean resubmitted) {
    public ApiTaskRun(String id,
        String taskId,
        String parentTaskRunId,
        String value,
        List<TaskRunAttempt> attempts,
        State state,
        Integer iteration,
        Boolean dynamic,
        Boolean forceExecution) {
        this(id, taskId, parentTaskRunId, value, attempts, state, iteration, dynamic, forceExecution, null);
    }

    public static ApiTaskRun of(TaskRun taskRun) {
        return new ApiTaskRun(
            taskRun.getId(), taskRun.getTaskId(), taskRun.getParentTaskRunId(), taskRun.getValue(), taskRun.getAttempts(), taskRun.getState(), taskRun.getIteration(),
            taskRun.getDynamic(), taskRun.getForceExecution(), taskRun.getResubmitted()
        );
    }
}
