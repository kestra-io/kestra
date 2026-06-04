package io.kestra.executor.testkit;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskOutput;
import io.kestra.core.repositories.TaskOutputRepositoryInterface;

/**
 * Map-backed {@link TaskOutputRepositoryInterface} so the real
 * {@link io.kestra.core.services.TaskOutputService} can run without a database.
 */
public class InMemoryTaskOutputRepository implements TaskOutputRepositoryInterface {
    private final Map<String, TaskOutput> outputs = new ConcurrentHashMap<>();
    private final AtomicInteger findByIdsBeforeFailure = new AtomicInteger(-1);

    /** Makes one {@link #findByIds} fail once {@code successes} others have succeeded, as a transient storage error would. */
    public void failOneFindByIdsAfter(int successes) {
        findByIdsBeforeFailure.set(successes);
    }

    @Override
    public Optional<TaskOutput> findById(String tenantId, String taskRunId) {
        return Optional.ofNullable(outputs.get(key(tenantId, taskRunId)));
    }

    @Override
    public TaskOutput save(TaskOutput taskOutput) {
        outputs.put(key(taskOutput.tenantId(), taskOutput.taskRunId()), taskOutput);
        return taskOutput;
    }

    @Override
    public List<TaskOutput> findByExecution(Execution execution) {
        return outputs.values().stream()
            .filter(output -> execution.getId().equals(output.executionId()))
            .toList();
    }

    @Override
    public List<TaskOutput> findByIds(String tenantId, List<String> taskRunIds) {
        if (findByIdsBeforeFailure.getAndUpdate(remaining -> Math.max(-1, remaining - 1)) == 0) {
            throw new IllegalStateException("Simulated read failure.");
        }
        return taskRunIds.stream()
            .map(taskRunId -> outputs.get(key(tenantId, taskRunId)))
            .filter(Objects::nonNull)
            .toList();
    }

    @Override
    public void deleteById(String tenantId, String taskRunId) {
        outputs.remove(key(tenantId, taskRunId));
    }

    @Override
    public int purgeByExecutionIds(List<String> executionIds) {
        int before = outputs.size();
        outputs.values().removeIf(output -> executionIds.contains(output.executionId()));
        return before - outputs.size();
    }

    private static String key(String tenantId, String taskRunId) {
        return tenantId + "|" + taskRunId;
    }
}
