package io.kestra.core.executor.command;

import com.fasterxml.jackson.annotation.JsonCreator;

import io.kestra.core.utils.Enums;

public enum ExecutionCommandType {
    CREATE,
    REPLAY,
    CHANGE_TASK_RUN_STATE,
    FORCE_RUN,
    PAUSE,
    RESCHEDULE,
    RESTART,
    RESTART_WORKING_DIRECTORY,
    RESUBMIT_TASK_RUN,
    RESUME,
    RESUME_FROM_BREAKPOINT,
    UNQUEUE,
    UPDATE_LABELS,
    UPDATE_STATUS,
    // ERROR
    INVALID;

    @JsonCreator
    static ExecutionCommandType from(final String s) {
        return Enums.getForNameIgnoreCase(s, ExecutionCommandType.class, INVALID);
    }
}
