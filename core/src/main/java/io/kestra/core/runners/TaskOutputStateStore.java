package io.kestra.core.runners;

import java.util.List;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskOutput;
import io.kestra.core.models.executions.TaskRun;

/**
 * Reads the stored task outputs, on any server including the workers.
 */
public interface TaskOutputStateStore {
    /**
     * Find the task outputs of the given task runs, in no particular order. Task runs without outputs are omitted.
     */
    List<TaskOutput> findByIds(String tenantId, List<String> taskRunIds);

    /**
     * Find the task outputs of all the task runs listed in the given execution.
     */
    default List<TaskOutput> findByExecution(Execution execution) {
        return findByIds(execution.getTenantId(), execution.getTaskRunList().stream().map(TaskRun::getId).toList());
    }
}
