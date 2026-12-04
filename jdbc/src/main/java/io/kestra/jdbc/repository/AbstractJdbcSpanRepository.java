package io.kestra.jdbc.repository;

import static org.jooq.impl.DSL.field;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import org.jooq.Condition;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;

import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.SpanEntry;
import io.kestra.core.repositories.ArrayListTotal;
import io.kestra.core.repositories.SpanRepositoryInterface;
import io.kestra.core.utils.ListUtils;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.model.Pageable;
import io.micronaut.data.model.Sort;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public abstract class AbstractJdbcSpanRepository extends AbstractJdbcCrudRepository<SpanEntry> implements SpanRepositoryInterface {
    public AbstractJdbcSpanRepository(io.kestra.jdbc.AbstractJdbcRepository<SpanEntry> jdbcRepository) {
        super(jdbcRepository);
    }

    @Override
    public int saveBatch(List<SpanEntry> items) {
        // A span without tenant is dropped as failing the batch would shut down the indexer and tracing is best-effort.
        List<SpanEntry> storable = ListUtils.emptyOnNull(items).stream().filter(span -> span.getTenantId() != null).toList();
        if (storable.size() < ListUtils.emptyOnNull(items).size()) {
            log.warn("Dropped {} span(s) without tenant.", ListUtils.emptyOnNull(items).size() - storable.size());
        }
        return super.saveBatch(storable);
    }

    @Override
    public ArrayListTotal<SpanEntry> findByExecutionId(String tenantId, String executionId, Pageable pageable) {
        List<String> traceIds = this.jdbcRepository.getDslContextWrapper().transactionResult(configuration -> DSL.using(configuration)
            .selectDistinct(field("trace_id", String.class))
            .from(this.jdbcRepository.getTable())
            .where(defaultFilter(tenantId))
            .and(field("execution_id").eq(executionId))
            .fetch(field("trace_id", String.class)));

        if (traceIds.isEmpty()) {
            return new ArrayListTotal<>(List.of(), 0);
        }

        return this.findPage(
            pageable,
            defaultFilter(tenantId),
            field("trace_id").in(traceIds),
            field("start_date").asc()
        );
    }

    @Override
    public ArrayListTotal<SpanEntry> findByTraceId(String tenantId, String traceId, Pageable pageable) {
        return this.findPage(
            pageable,
            defaultFilter(tenantId),
            field("trace_id").eq(traceId),
            field("start_date").asc()
        );
    }

    @Override
    public ArrayListTotal<SpanEntry> find(String tenantId, Pageable pageable, @Nullable List<QueryFilter> filters) {
        Pageable sorted = pageable.getSort().isSorted() ? pageable : Pageable.from(pageable.getNumber(), pageable.getSize(), Sort.of(Sort.Order.desc("startDate")));

        return this.findPage(sorted, defaultFilter(tenantId), this.filter(filters, "start_date", QueryFilter.Resource.TRACE));
    }

    @Override
    public Integer purge(Execution execution) {
        return deleteWhere(buildTenantCondition(execution.getTenantId()).and(field("execution_id", String.class).eq(execution.getId())), null);
    }

    @Override
    public Integer purge(List<Execution> executions) {
        return executions.stream()
            .collect(Collectors.groupingBy(execution -> Optional.ofNullable(execution.getTenantId()), Collectors.mapping(Execution::getId, Collectors.toList())))
            .entrySet().stream()
            .mapToInt(entry -> deleteWhere(buildTenantCondition(entry.getKey().orElse(null)).and(field("execution_id", String.class).in(entry.getValue())), null))
            .sum();
    }

    @Override
    public int purge(
        @Nullable String tenantId,
        @Nullable String namespace,
        @Nullable String flowId,
        @Nullable String executionId,
        @Nullable ZonedDateTime startDate,
        ZonedDateTime endDate,
        @Nullable Integer batchSize) {
        Condition condition = this.defaultFilter(tenantId)
            .and(field("start_date").lessOrEqual(endDate.toOffsetDateTime()));

        if (namespace != null) {
            if (flowId != null) {
                condition = condition.and(CaseSensitiveMatch.eq(field("namespace", String.class), namespace));
            } else {
                condition = condition
                    .and(CaseSensitiveMatch.eq(field("namespace", String.class), namespace).or(CaseSensitiveMatch.startsWith(field("namespace", String.class), namespace + ".")));
            }
        }

        if (flowId != null) {
            condition = condition.and(field("flow_id").eq(flowId));
        }

        if (executionId != null) {
            condition = condition.and(field("execution_id").eq(executionId));
        }

        if (startDate != null) {
            condition = condition.and(field("start_date").greaterOrEqual(startDate.toOffsetDateTime()));
        }

        return deleteWhere(condition, batchSize);
    }

    // The spans without namespace are visible to the whole tenant, and the ACL is anded onto a true condition as jOOQ drops a no-op condition from an OR.
    @Override
    protected Condition defaultFilter(String tenantId) {
        return buildTenantCondition(tenantId)
            .and(field("namespace").isNull().or(DSL.trueCondition().and(aclCondition(QueryFilter.Resource.EXECUTION))));
    }

    @Override
    protected Condition defaultFilter() {
        return DSL.trueCondition();
    }

    private int deleteWhere(Condition condition, @Nullable Integer batchSize) {
        return this.jdbcRepository.getDslContextWrapper().transactionResult(configuration ->
        {
            if (batchSize != null && configuration.dialect().family() == SQLDialect.MYSQL) {
                int total = 0;
                int deleted;
                do {
                    deleted = DSL.using(configuration)
                        .delete(this.jdbcRepository.getTable())
                        .where(condition)
                        .limit(batchSize)
                        .execute();
                    total += deleted;
                } while (deleted > 0);
                return total;
            }
            return DSL.using(configuration).delete(this.jdbcRepository.getTable()).where(condition).execute();
        });
    }
}
