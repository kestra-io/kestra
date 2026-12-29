package io.kestra.plugin.core.flow;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.utils.ListUtils;

/**
 * A flowable task that decides its next state from what its task run recorded (iterations, pause, decision).
 * It can only start over under a new task run: its task run is dropped for the executor to create it again.
 * <p>
 * Not for a {@link WorkingDirectory}, which starts over under the same task run once its children are dropped,
 * nor for a {@link Loop}, whose iterations are separate executions that are restarted one by one.
 */
public interface StatefulTask {
    List<Task> getErrors();

    List<Task> getFinally();

    /**
     * Whether a restart starts this task over instead of continuing its failed task run. A replay from the task always starts it over.
     * Defaults to true when the task failed by itself, and not because of a child or of its parent.
     */
    default boolean startsOverOnRestart(Execution execution, TaskRun failedTaskRun) {
        if (hasBeenEndedByItsParent(failedTaskRun)) {
            return false;
        }

        Set<String> handlerTaskIds = Stream.concat(ListUtils.emptyOnNull(this.getErrors()).stream(), ListUtils.emptyOnNull(this.getFinally()).stream())
            .map(Task::getId)
            .collect(Collectors.toSet());
        return execution.findChildren(failedTaskRun).stream()
            .filter(child -> !handlerTaskIds.contains(child.getTaskId()))
            .allMatch(child -> child.getState().isTerminatedNoFail());
    }

    /**
     * Whether the failure of its parent ended a task that had started to run, which leaves its last attempt unfinished,
     * whereas a task that fails by itself finishes it. A LoopUntil has no attempt between two iterations.
     */
    static boolean hasBeenEndedByItsParent(TaskRun failedTaskRun) {
        return failedTaskRun.getState().getHistories().stream().anyMatch(history -> State.Type.RUNNING == history.getState())
            && (failedTaskRun.lastAttempt() == null || !failedTaskRun.lastAttempt().getState().isTerminated());
    }
}
