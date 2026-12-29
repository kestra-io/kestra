package io.kestra.core.runners;

import java.util.List;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskOutput;
import io.kestra.core.repositories.TaskOutputRepositoryInterface;

import io.micronaut.context.annotation.Requires;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Default implementation of {@link TaskOutputStateStore}, for the servers that can access the repository.
 * Workers use a gRPC-based implementation instead.
 */
@Singleton
@Requires(beans = TaskOutputRepositoryInterface.class)
public class DefaultTaskOutputStateStore implements TaskOutputStateStore {
    private final TaskOutputRepositoryInterface taskOutputRepository;

    @Inject
    public DefaultTaskOutputStateStore(TaskOutputRepositoryInterface taskOutputRepository) {
        this.taskOutputRepository = taskOutputRepository;
    }

    @Override
    public List<TaskOutput> findByIds(String tenantId, List<String> taskRunIds) {
        return taskOutputRepository.findByIds(tenantId, taskRunIds);
    }

    @Override
    public List<TaskOutput> findByExecution(Execution execution) {
        return taskOutputRepository.findByExecution(execution);
    }
}
