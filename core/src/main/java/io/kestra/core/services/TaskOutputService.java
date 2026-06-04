package io.kestra.core.services;

import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import io.kestra.core.exceptions.InternalException;
import io.kestra.core.exceptions.KestraRuntimeException;
import io.kestra.core.exceptions.OutputLoadingException;
import io.kestra.core.models.executions.*;
import io.kestra.core.models.tasks.Output;
import io.kestra.core.repositories.TaskOutputRepositoryInterface;
import io.kestra.core.runners.LazyLoadingOutputMap;
import io.kestra.core.services.configuration.TaskOutputConfiguration;
import io.kestra.core.storages.NamespaceFactory;
import io.kestra.core.storages.StorageContext;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.utils.MapUtils;

import jakarta.inject.Singleton;

import static io.kestra.core.utils.Rethrow.throwFunction;

/**
 * Service to manage task outputs. It handles both saving and retrieving outputs, as well as the logic to decide
 * whether to store the output in the database or in an internal storage based on the configured limit.
 */
@Singleton
public class TaskOutputService extends AbstractOutputService {
    private final TaskOutputRepositoryInterface outputRepository;

    public TaskOutputService(TaskOutputRepositoryInterface outputRepository, StorageInterface storageInterface, NamespaceFactory namespaceFactory,
        NamespaceService namespaceService, TaskOutputConfiguration taskOutputConfiguration) {
        super(storageInterface, namespaceFactory, namespaceService, taskOutputConfiguration.limit());
        this.outputRepository = outputRepository;
    }

    /**
     * Save the outputs of a {@link TaskRunWithOutput}.
     * The outputs can be either stored directly in the database if they are below the configured limit, or in an internal storage if they exceed the limit.
     *
     * @see #saveOutputs(TaskRun, Map)
     * @see #saveOutputs(TaskRun, Output)
     */
    public void saveOutputs(TaskRunWithOutput taskRunWithOutput) throws InternalException {
        saveOutputs(taskRunWithOutput.taskRun(), taskRunWithOutput.outputs());
    }

    /**
     * Save the outputs of a task run.
     * The outputs can be either stored directly in the database if they are below the configured limit, or in an internal storage if they exceed the limit.
     *
     * @see #saveOutputs(TaskRun, Map)
     * @see #saveOutputs(TaskRunWithOutput)
     */
    public void saveOutputs(TaskRun taskRun, Output outputs) throws InternalException {
        Map<String, Object> outputMap = Optional.ofNullable(outputs).map(o -> o.toMap()).orElse(Collections.emptyMap());
        saveOutputs(taskRun, outputMap);
    }

    /**
     * Save the outputs of a task run from a map.
     *
     * @see #saveOutputs(TaskRun, Output)
     * @see #saveOutputs(TaskRunWithOutput)
     */
    public void saveOutputs(TaskRun taskRun, Map<String, Object> outputMap) throws InternalException {
        if (!MapUtils.isEmpty(outputMap)) {
            byte[] value = serialize(outputMap);
            var output = shouldStoreInInternalStorage(value)
                ? new TaskOutput(taskRun.getId(), taskRun.getTenantId(), taskRun.getExecutionId(), null, storeToInternalStorage(StorageContext.forTask(taskRun), value).toString())
                : new TaskOutput(taskRun.getId(), taskRun.getTenantId(), taskRun.getExecutionId(), value, null);
            outputRepository.save(output);
        }
    }

    /**
     * Save the outputs of a task run that ran again after a retry or a restart: outputs left by its previous run are
     * deleted when this run produced none, so they cannot be mistaken for this run's.
     */
    public void replaceOutputs(TaskRun taskRun, Map<String, Object> outputMap) throws InternalException {
        if (MapUtils.isEmpty(outputMap)) {
            outputRepository.deleteById(taskRun.getTenantId(), taskRun.getId());
            return;
        }
        saveOutputs(taskRun, outputMap);
    }

    /**
     * Get the outputs of a task run. This method will read the outputs from the database or from the internal storage depending on where they are stored.
     */
    @SuppressWarnings("deprecation")
    public Map<String, Object> getOutputs(TaskRun taskRun) throws InternalException {
        // pre 2.0 compatibility layer
        if (taskRun.getOutputs() != null) {
            return taskRun.getOutputs();
        }

        return outputRepository.findById(taskRun.getTenantId(), taskRun.getId())
            .map(throwFunction(output -> readOutput(taskRun, output)))
            .orElse(Collections.emptyMap());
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
        List<TaskOutput> allTaskOutputs = outputRepository.findByExecution(execution);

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
    public Map<String, Object> lazyOutputs(Execution execution) {
        Set<String> taskIds = taskIdsWithOutputs(execution);
        if (taskIds.isEmpty()) {
            return Collections.emptyMap();
        }

        return new LazyLoadingOutputMap(
            taskIds,
            taskId -> loadOutputs(execution, () -> computeOutputs(execution, taskId)),
            () -> loadOutputs(execution, () -> computeOutputs(execution))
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
        return mergeOutputs(taskRuns, outputRepository.findByIds(execution.getTenantId(), taskRunIds), taskRunsById(execution));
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

    private Map<String, Object> readOutput(TaskRun taskRun, TaskOutput taskOutput) throws InternalException {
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

    /**
     * Purge (hard delete) task outputs for a given list of executions.
     *
     * @return the number of deleted outputs
     */
    public int purge(List<Execution> executions) {
        return this.outputRepository.purgeByExecutionIds(executions.stream().map(Execution::getId).toList());
    }

    public void copyOutputs(TaskRun originalTaskRun, TaskRun newTaskRun) {
        var previousOutput = outputRepository.findById(originalTaskRun.getTenantId(), originalTaskRun.getId());
        if (previousOutput.isPresent()) {
            var newOutput = new TaskOutput(newTaskRun.getId(), newTaskRun.getTenantId(), newTaskRun.getExecutionId(), previousOutput.get().value(), previousOutput.get().uri());
            outputRepository.save(newOutput);
        }
    }
}
