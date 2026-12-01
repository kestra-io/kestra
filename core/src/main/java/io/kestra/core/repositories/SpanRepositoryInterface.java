package io.kestra.core.repositories;

import java.time.ZonedDateTime;
import java.util.List;

import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.SpanEntry;
import io.kestra.core.runners.IndexingRepository;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.model.Pageable;

public interface SpanRepositoryInterface extends IndexingRepository<SpanEntry> {
    /**
     * Finds the spans of the traces an execution belongs to, ordered by start date, whatever their execution.
     * Spans of any other tenant are never returned.
     */
    ArrayListTotal<SpanEntry> findByExecutionId(String tenantId, String executionId, Pageable pageable);

    /**
     * Finds the spans of a trace, ordered by start date.
     */
    ArrayListTotal<SpanEntry> findByTraceId(String tenantId, String traceId, Pageable pageable);

    /**
     * Searches the spans of a tenant, the most recent first unless the pageable is sorted.
     */
    ArrayListTotal<SpanEntry> find(String tenantId, Pageable pageable, @Nullable List<QueryFilter> filters);

    Integer purge(Execution execution);

    Integer purge(List<Execution> executions);

    /**
     * Purges the spans started between {@code startDate} and {@code endDate}.
     */
    int purge(
        @Nullable String tenantId,
        @Nullable String namespace,
        @Nullable String flowId,
        @Nullable String executionId,
        @Nullable ZonedDateTime startDate,
        ZonedDateTime endDate,
        @Nullable Integer batchSize
    );
}
