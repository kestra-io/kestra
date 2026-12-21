package io.kestra.core.services;

import java.util.List;

import io.kestra.core.models.executions.Execution;

/**
 * Purges data tied to executions that lives outside the OSS repositories, called by {@link ExecutionService} when executions are purged or deleted.
 */
public interface ExecutionDataPurger {
    /**
     * @return the number of purged entries
     */
    Integer purge(List<Execution> executions);
}
