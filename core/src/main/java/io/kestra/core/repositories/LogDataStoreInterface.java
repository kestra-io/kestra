package io.kestra.core.repositories;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.OptionalInt;

import org.slf4j.event.Level;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

import io.kestra.core.models.Plugin;
import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.runners.IndexingRepository;
import io.kestra.plugin.core.dashboard.data.Logs;

import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.Nullable;
import reactor.core.publisher.Flux;

public interface LogDataStoreInterface extends IndexingRepository<LogEntry>, QueryBuilderInterface<Logs.Fields>, Plugin {
    /**
     * Whether this log store supports on-demand deletion of log entries ({@code purge}/{@code deleteByQuery}/{@code deleteByFilters}/{@code deleteByIds}).
     * <p>
     * Backends whose entries can only expire via retention/TTL (e.g. GCP Cloud Logging) return {@code false}.
     * When {@code false}, all purge/delete methods must no-op and return {@code 0}, and must NOT call
     * {@link io.kestra.core.repositories.log.LogDataStoreAccessControl} delete hooks ({@code onDeleteBy*}) — otherwise a delete
     * audit event would be published for a deletion that never happened. Callers already tolerate a {@code 0} result.
     *
     * @return {@code true} by default.
     */
    default boolean canPurge() {
        return true;
    }

    /**
     * How this log store paginates its {@link Page}-returning finds — {@link PaginationType#OFFSET}
     * (random-access pages with an exact total; the default for JDBC/Elasticsearch) or
     * {@link PaginationType#CURSOR} (forward-only cursor with no total, for stateless external stores).
     * <p>
     * The mode must be advertised independently of any single response because the UI cannot guarantee its first
     * request is page 1 (it deep-links/restores page N).
     *
     * @return {@link PaginationType#OFFSET} by default.
     */
    default PaginationType paginationType() {
        return PaginationType.OFFSET;
    }

    /**
     * Finds all the log entries for the given tenant, execution and min log-level.
     * <p>
     * This method will verify the current user's permissions.
     *
     * @param tenantId The tenant'sID.
     * @param executionId The execution's ID.
     * @param minLevel The minimum log-level.
     * @return The list of log entries.
     */
    List<LogEntry> findByExecutionId(String tenantId, String executionId, Level minLevel);

    /**
     * Finds all the log entries for the given tenant, execution and min log-level.
     * <p>
     * This method will NOT verify the current user's permissions.
     *
     * @param tenantId The tenant'sID.
     * @param executionId The execution's ID.
     * @param minLevel The minimum log-level.
     * @return The list of log entries.
     */
    List<LogEntry> findByExecutionIdWithoutAcl(String tenantId, String executionId, Level minLevel);

    Page<LogEntry> findByExecutionId(String tenantId, String executionId, Level minLevel, Pageable pageable);

    /**
     * This method is the same as {@link #findByExecutionId(String, String, Level)} but with
     * namespace and flow as additional parameters so that the logs are only found if it is an execution for this flow.
     * <p>
     * This method is designed to be used in tasks that must check that they are allowed to access the namespace of the execution.
     */
    List<LogEntry> findByExecutionId(String tenantId, String namespace, String flowId, String executionId, Level minLevel);

    List<LogEntry> findByExecutionIdAndTaskId(String tenantId, String executionId, String taskId, Level minLevel);

    List<LogEntry> findByExecutionIdAndTaskIdWithoutAcl(String tenantId, String executionId, String taskId, Level minLevel);

    Page<LogEntry> findByExecutionIdAndTaskId(String tenantId, String executionId, String taskId, Level minLevel, Pageable pageable);

    /**
     * This method is the same as {@link #findByExecutionIdAndTaskId(String, String, String, Level)} but with
     * namespace and flow as additional parameters so that the logs are only found if it is an execution for this flow.
     * <p>
     * This method is designed to be used in tasks that must check that they are allowed to access the namespace of the execution.
     */
    List<LogEntry> findByExecutionIdAndTaskId(String tenantId, String namespace, String flowId, String executionId, String taskId, Level minLevel);

    List<LogEntry> findByExecutionIdAndTaskRunId(String tenantId, String executionId, String taskRunId, Level minLevel);

    List<LogEntry> findByExecutionIdAndTaskRunIdWithoutAcl(String tenantId, String executionId, String taskRunId, Level minLevel);

    Page<LogEntry> findByExecutionIdAndTaskRunId(String tenantId, String executionId, String taskRunId, Level minLevel, Pageable pageable);

    List<LogEntry> findByExecutionIdAndTaskRunIdAndAttempt(String tenantId, String executionId, String taskRunId, Level minLevel, Integer attempt);

    List<LogEntry> findByExecutionIdAndTaskRunIdAndAttemptWithoutAcl(String tenantId, String executionId, String taskRunId, Level minLevel, Integer attempt);

    Page<LogEntry> findByExecutionIdAndTaskRunIdAndAttempt(String tenantId, String executionId, String taskRunId, Level minLevel, Integer attempt, Pageable pageable);

    Page<LogEntry> find(
        Pageable pageable,
        @Nullable String tenantId,
        List<QueryFilter> filters);

    Flux<LogEntry> findAsync(
        @Nullable String tenantId,
        List<QueryFilter> filters);

    Flux<LogEntry> findAllAsync(@Nullable String tenantId);

    /**
     * A log entry together with its stable storage key (the unique row/document id), needed to
     * resume keyset pagination — the deserialized {@link LogEntry} does not carry its own key.
     */
    @Schema(name = "KeyedLog")
    record KeyedLog(
        @Nullable @Schema(description = "Storage key of the log, the input of DELETE /logs/by-ids; absent when the store has none.") String key,
        @JsonUnwrapped LogEntry log
    ) {}

    /**
     * Same as {@link #find(Pageable, String, List)}, with the storage key of each log.
     * The default leaves the key null, for stores that cannot address a single log.
     */
    default Page<KeyedLog> findWithKeys(Pageable pageable, @Nullable String tenantId, List<QueryFilter> filters) {
        return find(pageable, tenantId, filters).map(log -> new KeyedLog(null, log));
    }

    /**
     * Keyset-paginated fetch ordered by (timestamp ASC, key ASC), strictly after the given position.
     * Each call is an independent, short-lived query holding no cursor or transaction across calls,
     * so an arbitrarily large result set is exported one bounded page at a time without exhausting heap.
     * <p>
     * No ACL is enforced (hence {@code WithoutAcl}): this is called from log-shipping tasks that run
     * without a user context, so authorization must be checked by the caller before invoking it.
     *
     * @param afterTimestamp exclusive lower-bound timestamp — the window start (offset or lookback), always present
     * @param afterKey       exclusive lower-bound key paired with {@code afterTimestamp}, or null to resume on the timestamp alone
     * @param pageSize       maximum number of rows to return; fewer than this means the source is exhausted
     * @return up to {@code pageSize} keyed log entries in (timestamp, key) ascending order
     */
    List<KeyedLog> findAfterWithoutAcl(
        @Nullable String tenantId,
        List<QueryFilter> filters,
        Instant afterTimestamp,
        @Nullable String afterKey,
        int pageSize);

    LogEntry save(LogEntry log);

    Integer purge(Execution execution);

    Integer purge(List<Execution> executions);

    void deleteByQuery(String tenantId, String executionId, String taskId, String taskRunId, Level minLevel, Integer attempt);

    void deleteByQuery(String tenantId, String namespace, String flowId, String triggerId);

    void deleteByFilters(String tenantId, List<QueryFilter> filters);

    /**
     * Same as {@link #deleteByFilters}, reporting the number of deleted logs when the store knows it.
     *
     * @return the deleted count, or empty when the store cannot report it
     */
    default OptionalInt deleteByFiltersAndCount(String tenantId, List<QueryFilter> filters) {
        deleteByFilters(tenantId, filters);
        return OptionalInt.empty();
    }

    default int deleteByIds(String tenantId, List<String> ids) {
        return 0;
    }

    int deleteByQuery(String tenantId, String namespace, String flowId, String executionId, List<Level> logLevels, ZonedDateTime startDate, ZonedDateTime endDate, boolean purgeExecutionLogs,
        boolean purgeNonExecutionLogs, Integer batchSize);
}
