package io.kestra.core.models.executions;

import java.util.List;

import jakarta.annotation.Nullable;

public record LoopRun(Execution parent, String taskId, String taskRunId, int index, @Nullable String key, String value, List<Parent> parents, boolean parseValues, @Nullable Boolean valuesFromUri) {
    public LoopRun(Execution parent, String taskId, String taskRunId, int index, @Nullable String key, String value, List<Parent> parents, boolean parseValues) {
        this(parent, taskId, taskRunId, index, key, value, parents, parseValues, null);
    }

    public record Parent(int index, @Nullable String key, String value, boolean parseValues) {
    }
}
