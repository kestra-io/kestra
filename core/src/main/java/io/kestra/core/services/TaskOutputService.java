package io.kestra.core.services;

import java.util.*;

import io.kestra.core.exceptions.InternalException;
import io.kestra.core.models.executions.*;
import io.kestra.core.models.tasks.Output;
import io.kestra.core.repositories.TaskOutputRepositoryInterface;
import io.kestra.core.runners.DefaultTaskOutputStateStore;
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
    private final TaskOutputReader outputReader;

    public TaskOutputService(TaskOutputRepositoryInterface outputRepository, StorageInterface storageInterface, NamespaceFactory namespaceFactory,
        NamespaceService namespaceService, TaskOutputConfiguration taskOutputConfiguration) {
        super(storageInterface, namespaceFactory, namespaceService, taskOutputConfiguration.limit());
        this.outputRepository = outputRepository;
        this.outputReader = new TaskOutputReader(new DefaultTaskOutputStateStore(outputRepository), storageInterface, namespaceFactory, namespaceService);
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
            .map(throwFunction(output -> outputReader.readOutput(taskRun, output)))
            .orElse(Collections.emptyMap());
    }

    /**
     * Compute the outputs of an execution.
     * This method will read all outputs of the execution and compute the final outputs for each task run as needed for the RunContext variables.
     */
    public Map<String, Object> computeOutputs(Execution execution) {
        return outputReader.computeOutputs(execution);
    }

    /**
     * Returns the same outputs as {@link #computeOutputs(Execution)}, but reads them from the database or the internal
     * storage only when they are accessed.
     */
    public Map<String, Object> lazyOutputs(Execution execution) {
        return outputReader.lazyOutputs(execution);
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
