package io.kestra.jdbc.repository;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.jooq.*;
import org.jooq.Record;
import org.jooq.impl.DSL;

import io.kestra.core.exceptions.InvalidQueryFiltersException;
import io.kestra.core.exceptions.TypeConversionException;
import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.QueryFilter.Resource;
import io.kestra.core.models.dashboards.ColumnDescriptor;
import io.kestra.core.models.dashboards.DataFilter;
import io.kestra.core.models.dashboards.DataFilterKPI;
import io.kestra.core.models.dashboards.filters.AbstractFilter;
import io.kestra.core.models.triggers.TriggerId;
import io.kestra.core.repositories.ArrayListTotal;
import io.kestra.core.repositories.TriggerRepositoryInterface;
import io.kestra.core.scheduler.model.TriggerState;
import io.kestra.core.scheduler.model.TriggerType;
import io.kestra.core.scheduler.store.TriggerStateStore;
import io.kestra.core.utils.DateUtils;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.TypeConverter;
import io.kestra.jdbc.services.JdbcFilterService;
import io.kestra.plugin.core.dashboard.data.ITriggers;
import io.kestra.plugin.core.dashboard.data.Triggers;

import io.micronaut.data.model.Pageable;
import lombok.Getter;
import reactor.core.publisher.Flux;

public abstract class AbstractJdbcTriggerRepository extends AbstractJdbcCrudRepository<TriggerState> implements TriggerRepositoryInterface, TriggerStateStore {

    private static final Field<Object> NAMESPACE_FIELD = field("namespace");
    private static final Field<Long> NEXT_EVALUATION_EPOCH_FIELD = field("next_evaluation_epoch", Long.class);
    private static final Field<Boolean> LOCKED_FIELD = field("locked", Boolean.class);
    private static final Field<Integer> VNODE_FIELD = field("vnode", Integer.class);
    private static final Field<Object> FLOW_ID_FIELD = field("flow_id");
    private static final Field<Object> WORKER_ID_FIELD = field("worker_id");
    private static final Field<String> TYPE_FIELD = field("type", String.class);
    private static final Field<Object> VALUE_FIELD = field("value");
    private static final String NEXT_EVALUATION_DATE_COLUMN = "next_evaluation_date";
    private static final String LAST_TRIGGERED_DATE_COLUMN = "last_triggered_date";
    private static final Field<Object> KEY_FIELD = DSL.field(DSL.quotedName("key"));
    // The dashboard helpers resolve a field to a single quoted column, so both disabling flags are merged into this derived one.
    private static final String EFFECTIVELY_DISABLED_COLUMN = "effectively_disabled";
    private static final Field<Boolean> EFFECTIVELY_DISABLED_FIELD = DSL.field(triggerDisabledCondition()).as(EFFECTIVELY_DISABLED_COLUMN);
    private final JdbcFilterService filterService;

    @Getter
    private final Map<Triggers.Fields, String> fieldsMapping = Map.of(
        Triggers.Fields.ID, KEY_FIELD.getName(),
        Triggers.Fields.NAMESPACE, NAMESPACE_FIELD.getName(),
        Triggers.Fields.FLOW_ID, FLOW_ID_FIELD.getName(),
        Triggers.Fields.TRIGGER_ID, "trigger_id",
        Triggers.Fields.EXECUTION_ID, "execution_id",
        Triggers.Fields.NEXT_EXECUTION_DATE, NEXT_EVALUATION_DATE_COLUMN,
        Triggers.Fields.WORKER_ID, WORKER_ID_FIELD.getName(),
        Triggers.Fields.DISABLED, EFFECTIVELY_DISABLED_COLUMN
    );

    // MySQL types the derived column as an integer, so it is read as a boolean explicitly to keep `true` / `false` in the rows.
    @Override
    protected <F extends Enum<F>> Field<?> columnToField(ColumnDescriptor<?> column, Map<F, String> fieldsMapping) {
        if (column.getField() == Triggers.Fields.DISABLED) {
            return field(EFFECTIVELY_DISABLED_COLUMN, Boolean.class);
        }

        return super.columnToField(column, fieldsMapping);
    }

    private Table<Record> dashboardTable() {
        return DSL.select(DSL.asterisk(), EFFECTIVELY_DISABLED_FIELD)
            .from(this.jdbcRepository.getTable())
            .asTable("dashboard_triggers");
    }

    @Override
    public Set<Triggers.Fields> dateFields() {
        return Set.of(Triggers.Fields.NEXT_EXECUTION_DATE);
    }

    @Override
    public Triggers.Fields dateFilterField() {
        return Triggers.Fields.NEXT_EXECUTION_DATE;
    }

    public AbstractJdbcTriggerRepository(io.kestra.jdbc.AbstractJdbcRepository<TriggerState> jdbcRepository,
        JdbcFilterService filterService) {
        super(jdbcRepository);
        this.filterService = filterService;
    }

    @Override
    public Optional<TriggerState> findByIdWithoutAcl(TriggerId trigger) {
        return findOne(DSL.noCondition(), KEY_FIELD.eq(trigger.uid()));
    }

    @Override
    public List<TriggerState> findAll(String tenantId) {
        return this.jdbcRepository
            .getDslContextWrapper()
            .transactionResult(configuration ->
            {
                var select = DSL
                    .using(configuration)
                    .select(VALUE_FIELD)
                    .from(this.jdbcRepository.getTable())
                    .where(this.defaultFilter(tenantId));

                return this.jdbcRepository.fetch(select);
            });
    }

    @Override
    public List<TriggerState> findAllForAllTenants() {
        return this.jdbcRepository
            .getDslContextWrapper()
            .transactionResult(configuration ->
            {
                SelectJoinStep<Record1<Object>> select = DSL
                    .using(configuration)
                    .select(VALUE_FIELD)
                    .from(this.jdbcRepository.getTable());

                return this.jdbcRepository.fetch(select);
            });
    }

    @Override
    public TriggerState create(TriggerState trigger) {
        return this.jdbcRepository
            .getDslContextWrapper()
            .transactionResult(configuration ->
            {
                DSL.using(configuration)
                    .insertInto(this.jdbcRepository.getTable())
                    .set(KEY_FIELD, trigger.uid())
                    .set(this.jdbcRepository.persistFields(trigger))
                    .execute();

                return trigger;
            });
    }

    @Override
    public void delete(TriggerId trigger) {
        this.jdbcRepository
            .getDslContextWrapper()
            .transaction(configuration ->
            {
                DSL.using(configuration)
                    .delete(this.jdbcRepository.getTable())
                    .where(KEY_FIELD.eq(trigger.uid()))
                    .execute();
            });
    }

    @Override
    public ArrayListTotal<TriggerState> find(Pageable pageable, String tenantId, List<QueryFilter> filters) {
        return findPage(pageable, tenantId, this.computeFindCondition(filters, tenantId));
    }

    @Override
    public ArrayListTotal<TriggerState> find(Pageable pageable, String query, String tenantId, String namespace, String flowId, String workerId) {
        var condition = this.fullTextCondition(query).and(this.defaultFilter());

        if (namespace != null) {
            condition = condition.and(DSL.or(NAMESPACE_FIELD.eq(namespace), NAMESPACE_FIELD.startsWith(namespace + ".")));
        }

        if (flowId != null) {
            condition = condition.and(FLOW_ID_FIELD.eq(flowId));
        }

        if (workerId != null) {
            condition = condition.and(WORKER_ID_FIELD.eq(workerId));
        }

        return findPage(pageable, tenantId, condition);
    }

    @Override
    public Flux<TriggerState> find(String tenantId, List<QueryFilter> filters) {
        return findAsync(tenantId, this.computeFindCondition(filters, tenantId));
    }

    private Condition computeFindCondition(List<QueryFilter> filters, String tenantId) {
        // Validated here, on the full list, because OPERATION_ID/OPERATION_OUTCOME leaves are
        // pulled out below before `remainingFilters` ever reaches the nested `filter(...)` call
        // that would otherwise run this same validation.
        QueryFilter.validateQueryFilters(filters, Resource.TRIGGER);

        List<QueryFilter> operationFilters = filters == null ? List.of()
            : filters.stream()
                .filter(f -> f.isLeaf() && (f.field() == QueryFilter.Field.OPERATION_ID || f.field() == QueryFilter.Field.OPERATION_OUTCOME))
                .toList();
        List<QueryFilter> remainingFilters = filters == null ? null
            : filters.stream()
                .filter(f -> !operationFilters.contains(f))
                .toList();

        return filter(remainingFilters, null, Resource.TRIGGER).and(combinedNotificationItemCondition(tenantId, operationFilters));
    }

    /**
     * Same pattern as {@code AbstractJdbcExecutionRepository.combinedNotificationItemCondition}:
     * operationId/operationOutcome must match the same notification_items row, combined into a
     * single tenant-scoped IN subquery rather than built as two independent conditions.
     */
    private static Condition combinedNotificationItemCondition(String tenantId, List<QueryFilter> operationFilters) {
        if (operationFilters.isEmpty()) {
            return DSL.noCondition();
        }
        Condition combined = operationFilters.stream()
            .map(f -> AbstractJdbcRepository.notificationItemLeafCondition(f.field(), f.value(), f.operation()))
            .reduce(AbstractJdbcRepository.TENANT_ID_FIELD.eq(tenantId), Condition::and);
        return AbstractJdbcRepository.KEY_FIELD.in(
            DSL.select(AbstractJdbcRepository.notificationItemResourceIdField())
                .from(AbstractJdbcRepository.NOTIFICATION_ITEMS_TABLE)
                .where(combined)
        );
    }

    protected Condition fullTextCondition(String query) {
        return query == null ? DSL.noCondition() : jdbcRepository.fullTextCondition(List.of("fulltext"), query);
    }

    @Override
    protected Condition findQueryCondition(String query) {
        return fullTextCondition(query);
    }

    @Override
    protected Condition defaultFilter(String tenantId, boolean allowDeleted) {
        return buildTenantCondition(tenantId).and(aclCondition(Resource.TRIGGER));
    }

    @Override
    protected Condition defaultFilter() {
        return DSL.noCondition();
    }

    @Override
    public Function<String, String> sortMapping() throws IllegalArgumentException {
        // nextExecutionDate needs remapping, since its real column is next_evaluation_date.
        Map<String, String> mapper = Map.of("nextExecutionDate", NEXT_EVALUATION_DATE_COLUMN);

        return s -> mapper.getOrDefault(s, s);
    }

    @Override
    public ArrayListTotal<Map<String, Object>> fetchData(
        String tenantId,
        DataFilter<Triggers.Fields, ? extends ColumnDescriptor<Triggers.Fields>> descriptors,
        ZonedDateTime startDate,
        ZonedDateTime endDate,
        Pageable pageable) {
        return this.jdbcRepository
            .getDslContextWrapper()
            .transactionResult(configuration ->
            {
                DSLContext context = QueryTimeout.apply(configuration, descriptors.getQueryTimeout());

                Map<String, ? extends ColumnDescriptor<Triggers.Fields>> columnsWithoutDate = descriptors.getColumns().entrySet().stream()
                    .filter(entry -> entry.getValue().getField() == null || !dateFields().contains(entry.getValue().getField()))
                    .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

                boolean hasAgg = descriptors.getColumns().entrySet().stream().anyMatch(col -> col.getValue().getAgg() != null);
                // Generate custom fields for date as they probably need formatting
                // If they don't have aggs, we format datetime to minutes
                List<Field<Date>> dateFields = generateDateFields(descriptors, fieldsMapping, startDate, endDate, dateFields(), hasAgg ? null : DateUtils.GroupType.MINUTE);

                // Init request
                SelectConditionStep<Record> selectConditionStep = select(
                    context,
                    filterService,
                    columnsWithoutDate,
                    dateFields,
                    this.getFieldsMapping(),
                    dashboardTable(),
                    tenantId
                );

                // Apply Where filter
                selectConditionStep = where(selectConditionStep, filterService, descriptors.getWhere(), fieldsMapping);

                List<? extends ColumnDescriptor<Triggers.Fields>> columnsWithoutDateWithOutAggs = columnsWithoutDate.values().stream()
                    .filter(column -> column.getAgg() == null)
                    .toList();

                // Apply GroupBy for aggregation
                SelectHavingStep<Record> selectHavingStep = groupBy(
                    selectConditionStep,
                    columnsWithoutDateWithOutAggs,
                    dateFields,
                    fieldsMapping
                );

                // Apply OrderBy
                SelectSeekStepN<Record> selectSeekStep = orderBy(selectHavingStep, descriptors);

                // Fetch and paginate if provided
                return fetchSeekStep(selectSeekStep, pageable);
            });
    }

    @Override
    public Double fetchValue(String tenantId, DataFilterKPI<ITriggers.Fields, ? extends ColumnDescriptor<ITriggers.Fields>> dataFilter, ZonedDateTime startDate, ZonedDateTime endDate,
        boolean numeratorFilter) {
        return this.jdbcRepository.getDslContextWrapper().transactionResult(configuration ->
        {
            DSLContext context = QueryTimeout.apply(configuration, dataFilter.getQueryTimeout());
            ColumnDescriptor<ITriggers.Fields> columnDescriptor = dataFilter.getColumns();
            Field<?> field = columnToField(columnDescriptor, getFieldsMapping());
            if (columnDescriptor.getAgg() != null) {
                field = filterService.buildAggregation(field, columnDescriptor.getAgg());
            }

            List<AbstractFilter<ITriggers.Fields>> filters = new ArrayList<>(ListUtils.emptyOnNull(dataFilter.getWhere()));
            if (numeratorFilter) {
                filters.addAll(dataFilter.getNumerator());
            }

            SelectConditionStep selectStep = context
                .select(field)
                .from(dashboardTable())
                .where(this.defaultFilter(tenantId));

            var selectConditionStep = where(
                selectStep,
                filterService,
                filters,
                getFieldsMapping()
            );

            Record result = selectConditionStep.fetchOne();
            if (result != null) {
                return result.getValue(field, Double.class);
            } else {
                return null;
            }
        });
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public List<TriggerState> findAllForVNodes(Set<Integer> vNodes) {
        return this.jdbcRepository
            .getDslContextWrapper()
            .transactionResult(
                configuration -> DSL.using(configuration)
                    .select(VALUE_FIELD)
                    .from(this.jdbcRepository.getTable())
                    .where(VNODE_FIELD.in(vNodes))
                    .fetch()
            )
            .map(r -> this.jdbcRepository.deserialize(r.get("value", String.class)));
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public List<TriggerState> findTriggersEligibleForScheduling(ZonedDateTime now, Set<Integer> vNodes, boolean locked) {
        final long epochMilli = now.toInstant().toEpochMilli();
        return this.jdbcRepository
            .getDslContextWrapper()
            .transactionResult(
                configuration -> DSL.using(configuration)
                    .select(VALUE_FIELD)
                    .from(this.jdbcRepository.getTable())
                    .where(NEXT_EVALUATION_EPOCH_FIELD.le(epochMilli).or(NEXT_EVALUATION_EPOCH_FIELD.isNull()))
                    .and(LOCKED_FIELD.isNull().or(LOCKED_FIELD.eq(locked)))
                    .and(VNODE_FIELD.in(vNodes))
                    .and(TYPE_FIELD.isNull().or(TYPE_FIELD.in(TriggerType.EVALUATED_BY_SCHEDULER.stream().map(Enum::name).toList())))
                    .orderBy(NEXT_EVALUATION_EPOCH_FIELD.asc())
                    .fetch()
            )
            .map(r -> this.jdbcRepository.deserialize(r.get("value", String.class)));
    }

    @Override
    protected Name getColumnName(QueryFilter.Field field) {
        if (field == QueryFilter.Field.SOURCE) {
            return DSL.quotedName("type");
        }
        return super.getColumnName(field);
    }

    @Override
    protected Condition lockedCondition(Object value, QueryFilter.Op operation) {
        boolean lockedValue = TypeConverter.toBoolean(value);
        return switch (operation) {
            case EQUALS -> DSL.field(DSL.quotedName("locked")).eq(lockedValue);
            default -> throw new InvalidQueryFiltersException("Unsupported operation for LOCKED: " + operation);
        };
    }

    @Override
    protected Condition lastTriggeredDateCondition(Object value, QueryFilter.Op operation) {
        return triggerDateFieldCondition(value, operation, LAST_TRIGGERED_DATE_COLUMN, QueryFilter.Field.LAST_TRIGGERED_DATE);
    }

    @Override
    protected Condition nextExecutionDateCondition(Object value, QueryFilter.Op operation) {
        return triggerDateFieldCondition(value, operation, NEXT_EVALUATION_DATE_COLUMN, QueryFilter.Field.NEXT_EXECUTION_DATE);
    }

    private Condition triggerDateFieldCondition(Object value, QueryFilter.Op operation, String column, QueryFilter.Field field) {
        // Accept ISO-8601 durations (e.g. PT24H) as "last N hours" — same semantics as TIME_RANGE
        try {
            Duration duration = TypeConverter.toDuration(value);
            ZonedDateTime threshold = ZonedDateTime.now().minus(duration);
            return applyDateCondition(threshold.toOffsetDateTime(), QueryFilter.Op.GREATER_THAN_OR_EQUAL_TO, column);
        } catch (TypeConversionException ignored) {
            // Not a duration — fall through to absolute date parsing
        }
        try {
            OffsetDateTime dateTime = TypeConverter.toZonedDateTime(value).toOffsetDateTime();
            return applyDateCondition(dateTime, operation, column);
        } catch (TypeConversionException e) {
            throw new InvalidQueryFiltersException("Invalid date or duration value for " + field + ": " + value);
        }
    }

    @Override
    abstract protected Field<Date> formatDateField(String dateField, DateUtils.GroupType groupType);

}
