package io.kestra.core.runners;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonIgnore;

import io.kestra.core.models.HasUID;
import io.kestra.core.models.flows.State;

import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Value;

@Value
@AllArgsConstructor
@Builder
public class ExecutionDelay implements HasUID {
    @NotNull
    String taskRunId;

    @NotNull
    String executionId;

    @NotNull
    Instant date;

    @NotNull
    State.Type state;

    @NotNull
    DelayType delayType;

    @Override
    @JsonIgnore
    public String uid() {
        // a LoopUntil max duration deadline lives next to the delay of its next iteration, so it needs its own key
        if (delayType == DelayType.LOOP_UNTIL_MAX_DURATION) {
            return String.join("_", executionId, taskRunId, "maxDuration");
        }

        return String.join("_", executionId, taskRunId);
    }

    /**
     * For previous version, return RESUME_FLOW by default as it was the only case
     *
     * @return DelayType representing the action to do when
     */
    public DelayType getDelayType() {
        return delayType == null ? DelayType.RESUME_FLOW : delayType;
    }

    public enum DelayType {
        RESUME_FLOW,
        RESTART_FAILED_TASK,
        RESTART_FAILED_FLOW,
        RESTART_FLOWABLE,
        CONTINUE_FLOWABLE,
        LOOP_UNTIL_MAX_DURATION,
    }
}
