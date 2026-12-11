package io.kestra.core.models.executions.statistics;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.State;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.MapUtils;

import jakarta.annotation.Nullable;

public record TaskRunStateCounts(Map<String, Map<State.Type, Integer>> counts) {
    public static final int MAX_TASK_IDS = 100;
    private static final TaskRunStateCounts EMPTY = new TaskRunStateCounts(Map.of());

    public static TaskRunStateCounts of(List<TaskRun> taskRuns) {
        if (ListUtils.isEmpty(taskRuns)) {
            return EMPTY;
        }

        Map<String, Map<State.Type, Integer>> counts = new LinkedHashMap<>();
        for (TaskRun taskRun : taskRuns) {
            State.Type state = taskRun.getState().getCurrent();
            if (state.isTerminated()) {
                increment(counts, taskRun.getTaskId(), state, 1);
            }
        }
        return counts.isEmpty() ? EMPTY : new TaskRunStateCounts(counts);
    }

    public boolean isEmpty() {
        return counts.isEmpty();
    }

    public TaskRunStateCounts plus(@Nullable TaskRunStateCounts other) {
        if (other == null || other.isEmpty()) {
            return this;
        }

        Map<String, Map<State.Type, Integer>> merged = copyOf(this.counts);
        other.counts.forEach(
            (taskId, byState) -> byState.forEach((state, count) -> increment(merged, taskId, state, count))
        );
        return new TaskRunStateCounts(merged);
    }

    public Map<String, Map<String, Integer>> toMap() {
        Map<String, Map<String, Integer>> map = LinkedHashMap.newLinkedHashMap(counts.size());
        counts.forEach((taskId, byState) ->
        {
            Map<String, Integer> byStateName = LinkedHashMap.newLinkedHashMap(byState.size());
            byState.forEach((state, count) -> byStateName.put(state.name(), count));
            map.put(taskId, byStateName);
        });
        return map;
    }

    @SuppressWarnings("unchecked")
    public static TaskRunStateCounts fromMap(@Nullable Map<String, ?> map) {
        if (MapUtils.isEmpty(map)) {
            return EMPTY;
        }

        Map<String, Map<State.Type, Integer>> counts = new LinkedHashMap<>();
        map.forEach(
            (taskId, byStateName) -> ((Map<String, Object>) byStateName).forEach(
                (state, count) -> increment(counts, taskId, State.Type.valueOf(state), ((Number) count).intValue())
            )
        );
        return counts.isEmpty() ? EMPTY : new TaskRunStateCounts(counts);
    }

    private static Map<String, Map<State.Type, Integer>> copyOf(Map<String, Map<State.Type, Integer>> counts) {
        Map<String, Map<State.Type, Integer>> copy = LinkedHashMap.newLinkedHashMap(counts.size());
        counts.forEach((taskId, byState) ->
        {
            Map<State.Type, Integer> byStateCopy = new EnumMap<>(State.Type.class);
            byStateCopy.putAll(byState);
            copy.put(taskId, byStateCopy);
        });
        return copy;
    }

    private static void increment(Map<String, Map<State.Type, Integer>> counts, String taskId, State.Type state, int count) {
        Map<State.Type, Integer> byState = counts.get(taskId);
        if (byState == null) {
            if (counts.size() >= MAX_TASK_IDS) {
                return;
            }
            byState = new EnumMap<>(State.Type.class);
            counts.put(taskId, byState);
        }
        byState.merge(state, count, Integer::sum);
    }
}
