package io.kestra.core.models.executions;

import java.util.Map;

import io.kestra.core.models.executions.statistics.TaskRunStateCounts;
import io.kestra.core.models.executions.statistics.TaskRunStatistic;
import io.kestra.core.models.flows.State;
import io.kestra.core.queues.event.DispatchEvent;

import jakarta.annotation.Nullable;

/**
 * Event emitted by the executor to communicate a loop sub-execution state change to its parent execution.
 * The {@code state} field drives how the parent reacts: a {@link State.Type#PAUSED} state pauses the
 * parent loop task run, a {@link State.Type#RESTARTED} restart from a pause;
 * any terminated state ends or advances the loop iteration.
 */
public record LoopExecutionEvent(
    LoopRun loopRun,
    String executionId,
    State.Type state,
    @Nullable Map<String, Object> outputs,
    @Nullable TaskRunStatistic taskRunStatistic,
    @Nullable TaskRunStateCounts taskRunStateCounts) implements DispatchEvent {

    public LoopExecutionEvent(LoopRun loopRun, String executionId, State.Type state, @Nullable Map<String, Object> outputs, @Nullable TaskRunStatistic taskRunStatistic) {
        this(loopRun, executionId, state, outputs, taskRunStatistic, null);
    }

    @Override
    public String key() {
        return executionId;
    }

    public String toStringState() {
        return "LoopExecutionEvent(" +
            "id=" + this.loopRun.taskRunId() +
            ", taskId=" + this.loopRun.taskId() +
            ", value=" + this.loopRun.value() +
            ", index=" + this.loopRun.index() +
            ", state=" + state +
            ", taskRunStatistic=" + taskRunStatistic +
            ")";
    }
}
