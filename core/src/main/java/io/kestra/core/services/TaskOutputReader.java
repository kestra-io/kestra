package io.kestra.core.services;

import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import io.kestra.core.exceptions.InternalException;
import io.kestra.core.exceptions.KestraRuntimeException;
import io.kestra.core.exceptions.OutputLoadingException;
import io.kestra.core.models.executions.*;
import io.kestra.core.runners.LazyLoadingOutputMap;
import io.kestra.core.runners.TaskOutputStateStore;
import io.kestra.core.runners.TaskOutputsReference;
import io.kestra.core.storages.NamespaceFactory;
import io.kestra.core.storages.StorageContext;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.utils.MapUtils;

import io.micronaut.core.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Reads the task outputs of an execution and merges them as needed for the RunContext variables.
 * Unlike {@link TaskOutputService}, it is also available on the workers.
 */
@Singleton
public class TaskOutputReader extends AbstractOutputService {
    private final TaskOutputStateStore outputStateStore;

    @Inject
    public TaskOutputReader(TaskOutputStateStore outputStateStore, StorageInterface storageInterface, NamespaceFactory namespaceFactory, NamespaceService namespaceService) {
        super(storageInterface, namespaceFactory, namespaceService, -1);
        this.outputStateStore = outputStateStore;
    }

    /**
     * Compute the outputs of an execution.
     * This method will read all outputs of the execution and compute the final outputs for each task run as needed for the RunContext variables.
     */
    public Map<String, Object> computeOutputs(Execution execution) {
        if (execution == null || execution.getTaskRunList() == null) {
            return Collections.emptyMap();
        }

        Map<String, TaskRun> byIds = taskRunsById(execution);

        // load all outputs
        List<TaskOutput> allTaskOutputs = outputStateStore.findByExecution(execution);

        Map<String, Object> result = new LinkedHashMap<>();
        execution.getTaskRunList().stream()
            .collect(Collectors.groupingBy(taskRun -> taskRun.getTaskId()))
            .forEach((taskId, taskRuns) -> result.put(taskId, mergeOutputs(taskRuns, allTaskOutputs, byIds)));

        if (execution.getLoopRun() != null) {
            result.putAll(computeOutputs(execution.getLoopRun().parent()));
        }

        return result;
    }

    /**
     * Returns the same outputs as {@link #computeOutputs(Execution)}, but reads them from the database or the internal
     * storage only when they are accessed.
     */
    public Map<String, Object> lazyOutputs(@Nullable Execution execution) {
        Set<String> taskIds = taskIdsWithOutputs(execution);
        if (taskIds.isEmpty()) {
            return Collections.emptyMap();
        }

        return new LazyLoadingOutputMap(
            taskIds,
            taskId -> loadOutputs(execution, () -> computeOutputs(execution, taskId)),
            () -> loadOutputs(execution, () -> computeOutputs(execution)),
            () -> TaskOutputsReference.of(execution)
        );
    }

    private static Map<String, Object> loadOutputs(Execution execution, Supplier<Map<String, Object>> loader) {
        try {
            return loader.get();
        } catch (RuntimeException e) {
            throw new OutputLoadingException("Unable to load the task outputs of execution '%s'.".formatted(execution.getId()), e);
        }
    }

    private Map<String, Object> computeOutputs(Execution execution, String taskId) {
        // same precedence as computeOutputs(Execution): the parent of a loop execution wins
        if (execution.getLoopRun() != null && taskIdsWithOutputs(execution.getLoopRun().parent()).contains(taskId)) {
            return computeOutputs(execution.getLoopRun().parent(), taskId);
        }

        List<TaskRun> taskRuns = execution.getTaskRunList().stream().filter(taskRun -> taskId.equals(taskRun.getTaskId())).toList();
        @SuppressWarnings("deprecation")
        List<String> taskRunIds = taskRuns.stream().filter(taskRun -> taskRun.getOutputs() == null).map(TaskRun::getId).toList();
        return mergeOutputs(taskRuns, outputStateStore.findByIds(execution.getTenantId(), taskRunIds), taskRunsById(execution));
    }

    private static Set<String> taskIdsWithOutputs(Execution execution) {
        if (execution == null || execution.getTaskRunList() == null) {
            return Collections.emptySet();
        }

        Set<String> taskIds = execution.getTaskRunList().stream().map(TaskRun::getTaskId).collect(Collectors.toCollection(LinkedHashSet::new));
        if (execution.getLoopRun() != null) {
            taskIds.addAll(taskIdsWithOutputs(execution.getLoopRun().parent()));
        }
        return taskIds;
    }

    /**
     * Pre-computes the map of taskrun by id to avoid traversing the list of all taskrun for each taskrun.
     */
    private static Map<String, TaskRun> taskRunsById(Execution execution) {
        return execution.getTaskRunList().stream().collect(Collectors.toMap(taskRun -> taskRun.getId(), taskRun -> taskRun));
    }

    /**
     * Merges the outputs of all the runs of a single task.
     */
    private Map<String, Object> mergeOutputs(List<TaskRun> taskRuns, List<TaskOutput> allTaskOutputs, Map<String, TaskRun> byIds) {
        Map<String, Object> taskOutputs = new LinkedHashMap<>();
        for (TaskRun current : taskRuns) {
            // pre 2.0 compatibility layer
            @SuppressWarnings("deprecation")
            Map<String, Object> outputMap = current.getOutputs();
            if (outputMap == null) {
                var outputs = allTaskOutputs.stream().filter(it -> it.taskRunId().equals(current.getId()))
                    .findAny();
                if (outputs.isPresent()) {
                    try {
                        outputMap = readOutput(current, outputs.get());
                    } catch (InternalException e) {
                        throw new KestraRuntimeException(e);
                    }
                }
            }

            if (outputMap != null) {
                if (current.getIteration() != null) {
                    // If one of two of the map is null in the merge() method, we just return the other
                    taskOutputs = MapUtils.merge(taskOutputs, outputs(current, outputMap, byIds));
                } else {
                    taskOutputs.putAll(outputs(current, outputMap, byIds));
                }
            }
        }
        return taskOutputs;
    }

    Map<String, Object> readOutput(TaskRun taskRun, TaskOutput taskOutput) throws InternalException {
        return read(() -> StorageContext.forTask(taskRun), taskOutput.value(), taskOutput.uri());
    }

    private Map<String, Object> outputs(TaskRun taskRun, Map<String, Object> outputs, Map<String, TaskRun> byIds) {
        List<TaskRun> parents = findParents(taskRun, byIds)
            .stream()
            .filter(r -> r.getValue() != null)
            .toList();

        if (parents.isEmpty()) {
            if (taskRun.getValue() == null) {
                return outputs;
            } else {
                return Map.of(taskRun.getValue(), outputs);
            }
        }

        Map<String, Object> result = LinkedHashMap.newLinkedHashMap(1);
        Map<String, Object> current = result;

        for (TaskRun t : parents) {
            HashMap<String, Object> item = LinkedHashMap.newLinkedHashMap(1);
            current.put(t.getValue(), item);
            current = item;
        }

        if (taskRun.getValue() != null) {
            current.put(taskRun.getValue(), outputs);
        } else {
            current.putAll(outputs);
        }

        return result;
    }

    /**
     * Find all parents from this {@link TaskRun}. This method does the same as #Execution.findParents(TaskRun
     * taskRun) but for performance reason, as it's called a lot, we pre-compute the map of taskrun
     * by ID and use it here.
     */
    private List<TaskRun> findParents(TaskRun taskRun, Map<String, TaskRun> taskRunById) {
        if (taskRun.getParentTaskRunId() == null || taskRunById.isEmpty()) {
            return Collections.emptyList();
        }

        List<TaskRun> result = new ArrayList<>();
        boolean ended = false;
        while (!ended) {
            final TaskRun finalTaskRun = taskRun;
            TaskRun find = taskRunById.get(finalTaskRun.getParentTaskRunId());

            if (find != null) {
                result.add(find);
                taskRun = find;
            } else {
                ended = true;
            }
        }

        Collections.reverse(result);

        return result;
    }
}
