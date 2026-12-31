package io.kestra.jdbc.repository;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.*;
import java.util.stream.Stream;

import org.jooq.*;
import org.jooq.Record;
import org.jooq.impl.DSL;
import org.jooq.impl.SQLDataType;
import org.slf4j.event.Level;

import io.kestra.core.contexts.configuration.SystemFlowsConfiguration;
import io.kestra.core.exceptions.InvalidQueryFiltersException;
import io.kestra.core.models.AccessScope;
import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.QueryFilter.Op;
import io.kestra.core.models.QueryFilter.Resource;
import io.kestra.core.models.dashboards.ColumnDescriptor;
import io.kestra.core.models.dashboards.DataFilter;
import io.kestra.core.models.dashboards.Order;
import io.kestra.core.models.dashboards.filters.AbstractFilter;
import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.models.flows.FlowScope;
import io.kestra.core.models.flows.State;
import io.kestra.core.repositories.ArrayListTotal;
import io.kestra.core.repositories.ExecutionRepositoryInterface.ChildFilter;
import io.kestra.core.repositories.NamespaceAccessControl;
import io.kestra.core.utils.DateUtils;
import io.kestra.core.utils.Either;
import io.kestra.core.utils.Enums;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.TypeConverter;
import io.kestra.jdbc.JsonBytesBinding;
import io.kestra.jdbc.services.JdbcFilterService;

import io.micronaut.context.BeanProvider;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.model.Pageable;
import jakarta.inject.Inject;
import lombok.Getter;

public abstract class AbstractJdbcRepository {
    public static final Field<Boolean> DELETED_FIELD = field("deleted", Boolean.class);
    public static final Field<String> TENANT_ID_FIELD = field("tenant_id", String.class);
    public static final Field<String> KEY_FIELD = field("key", String.class);
    public static final Field<Object> VALUE_FIELD = field("value", Object.class);
    /**
     * The value column read as UTF-8 bytes, for hot reads whose record goes through the repository's {@code map},
     * on a repository without a custom deserializer.
     */
    public static final Field<byte[]> VALUE_BYTES_FIELD = DSL.field(
        DSL.quotedName("value"),
        SQLDataType.OTHER.asConvertedDataType(new JsonBytesBinding())
    );

    protected static final int FETCH_SIZE = 100;

    /**
     * The {@code notification_items} table, correlated against {@code executions} to answer
     * {@link QueryFilter.Field#OPERATION_ID}/{@link QueryFilter.Field#OPERATION_OUTCOME} filters.
     * Safe to reference unconditionally here since those two fields are only reachable through
     * {@link QueryFilter.Resource#EXECUTION}.
     * <p>
     * Built from a plain (single-argument) {@code DSL.table(String)}, like every other table in
     * this module — that renders the identifier unquoted, matching how the table was declared in
     * its migration and how {@code executions} itself is referenced, so H2's uppercase-folding of
     * unquoted identifiers resolves both consistently. Its columns, in contrast, are declared
     * quoted in every migration, hence {@code DSL.quotedName(...)} below.
     */
    static final Table<?> NOTIFICATION_ITEMS_TABLE = DSL.table("notification_items");

    /**
     * Operations valid on the {@link QueryFilter.Field#LABELS} field when its value is a plain
     * string, i.e. {@code filters[labels][OP]=value} with no label key. Every other operation
     * requires a keyed map value ({@code filters[labels][OP][key]=value}).
     */
    private static final Set<Op> SCALAR_LABEL_OPS = EnumSet.of(Op.CONTAINS, Op.NOT_CONTAINS, Op.IS_NULL, Op.IS_NOT_NULL);

    @Getter
    @Inject
    // Micronaut field-injects this for bean-managed repositories; log-store plugins (deserialized,
    // not bean-managed) set it in AbstractJdbcLogDataStore.initFrom — hence protected, not private.
    protected SystemFlowsConfiguration systemFlowsConfiguration;

    @Inject
    // Injected lazily as a provider: the EE bean depends on the
    // role repository, which itself extends this base, so eager injection would be a circular dependency.
    protected BeanProvider<NamespaceAccessControl> namespaceAccessControlProvider;

    protected NamespaceAccessControl namespaceAccessControl() {
        return namespaceAccessControlProvider != null ? namespaceAccessControlProvider.get() : NamespaceAccessControl.GLOBAL;
    }

    protected Condition defaultFilter() {
        return DELETED_FIELD.eq(false);
    }

    protected Condition defaultFilter(Boolean allowDeleted) {
        return allowDeleted ? DELETED_FIELD.in(true, false) : DELETED_FIELD.eq(false);
    }

    protected Condition defaultFilter(String tenantId) {
        return this.defaultFilter(tenantId, false);
    }

    protected Condition defaultFilter(String tenantId, boolean allowDeleted) {
        var tenant = buildTenantCondition(tenantId);

        // Always include `deleted` in the query filters as most database optimizers can only use and index if the leftmost columns are used in the query
        return allowDeleted ? tenant.and(DELETED_FIELD.in(true, false)) : tenant.and(DELETED_FIELD.eq(false));
    }

    protected Condition defaultFilterWithNoACL(String tenantId) {
        return defaultFilterWithNoACL(tenantId, false);
    }

    protected Condition defaultFilterWithNoACL(String tenantId, boolean deleted) {
        var tenant = buildTenantCondition(tenantId);

        // Always include `deleted` in the query filters as most database optimizers can only use and index if the leftmost columns are used in the query
        return deleted ? tenant.and(DELETED_FIELD.in(true, false)) : tenant.and(DELETED_FIELD.eq(false));
    }

    protected Condition aclCondition(Resource resource) {
        return aclCondition(resource, "namespace");
    }

    /**
     * The one namespace-ACL clause every JDBC repository ANDs onto its tenant filter, translating the
     * backend-agnostic {@link AccessScope} from {@link NamespaceAccessControl} into jOOQ: {@code GLOBAL}
     * imposes no restriction, {@code DENY_ALL} matches nothing, {@code NAMESPACES} matches a granted
     * namespace or its dot-delimited subtree ({@code io.kestrax} is not inside {@code io.kestra}).
     *
     * @param namespaceColumn the column holding the namespace, which is not always named {@code namespace}.
     */
    protected Condition aclCondition(Resource resource, String namespaceColumn) {
        AccessScope scope = namespaceAccessControl().namespaceScope(resource);
        Field<String> column = field(namespaceColumn, String.class);
        return switch (scope.kind()) {
            case GLOBAL -> DSL.noCondition();
            case DENY_ALL -> DSL.falseCondition();
            case NAMESPACES -> {
                List<Condition> ors = new ArrayList<>(scope.namespaces().size() * 2);
                for (String namespace : scope.namespaces()) {
                    ors.add(CaseSensitiveMatch.eq(column, namespace));
                    ors.add(CaseSensitiveMatch.startsWith(column, namespace + "."));
                }
                yield DSL.or(ors);
            }
        };
    }

    protected Condition buildTenantCondition(String tenantId) {
        return TENANT_ID_FIELD.eq(requireTenantId(tenantId));
    }

    /**
     * Only for tables that also hold instance-level rows, which a null tenant selects.
     */
    protected Condition buildTenantOrInstanceCondition(@Nullable String tenantId) {
        return tenantId == null ? TENANT_ID_FIELD.isNull() : TENANT_ID_FIELD.eq(tenantId);
    }

    protected static String requireTenantId(String tenantId) {
        if (tenantId == null) {
            throw new IllegalArgumentException("A tenant id is required for this query.");
        }
        return tenantId;
    }

    /**
     * Null-safe equality condition: {@code field = value} in SQL never matches a NULL value, so a
     * plain {@code field.eq(value)} silently drops rows when {@code value} is null. Use this whenever
     * {@code value} models an optional scope that is genuinely persisted as {@code NULL}.
     */
    // Used in EE
    protected <T> Condition eqOrIsNull(Field<T> field, T value) {
        return value == null ? field.isNull() : field.eq(value);
    }

    public static Field<Object> field(String name) {
        return DSL.field(DSL.quotedName(name));
    }

    public static <T> Field<T> field(String name, Class<T> cls) {
        return DSL.field(DSL.quotedName(name), cls);
    }

    protected List<Field<?>> groupByFields(Duration duration) {
        return groupByFields(duration, null, null);
    }

    protected List<Field<?>> groupByFields(Duration duration, boolean withAs) {
        return groupByFields(duration, null, null, withAs);
    }

    protected Field<Integer> weekFromTimestamp(Field<Timestamp> timestampField) {
        return DSL.week(timestampField);
    }

    /**
     * The timestamp expression that {@link #groupByFields} extracts date parts from.
     * <p>
     * It must yield <em>UTC</em> wall-clock parts, because
     * {@link io.kestra.jdbc.AbstractJdbcRepository#getDate} reassembles them in UTC. The default is
     * correct for H2 and MySQL, whose date columns already hold UTC wall-clock values. Postgres
     * stores {@code TIMESTAMPTZ}, for which a plain cast to {@code timestamp} resolves in the
     * session timezone, so it overrides this.
     */
    protected Field<Timestamp> groupByTimestampField(String dateField) {
        return DSL.timestamp(field(dateField, Date.class));
    }

    protected List<Field<?>> groupByFields(Duration duration, @Nullable String dateField, @Nullable DateUtils.GroupType groupBy) {
        return groupByFields(duration, dateField, groupBy, true);
    }

    protected List<Field<?>> groupByFields(Duration duration, @Nullable String dateField, @Nullable DateUtils.GroupType groupBy, boolean withAs) {
        String field = dateField != null ? dateField : "timestamp";
        Field<Timestamp> timestamp = groupByTimestampField(field);
        Field<Integer> month = withAs ? DSL.month(timestamp).as("month") : DSL.month(timestamp);
        Field<Integer> year = withAs ? DSL.year(timestamp).as("year") : DSL.year(timestamp);
        Field<Integer> day = withAs ? DSL.day(timestamp).as("day") : DSL.day(timestamp);
        Field<Integer> week = withAs ? weekFromTimestamp(timestamp).as("week") : weekFromTimestamp(timestamp);
        Field<Integer> hour = withAs ? DSL.hour(timestamp).as("hour") : DSL.hour(timestamp);
        Field<Integer> minute = withAs ? DSL.minute(timestamp).as("minute") : DSL.minute(timestamp);

        if (groupBy == DateUtils.GroupType.MONTH || duration.toDays() > DateUtils.GroupValue.MONTH.getValue()) {
            return List.of(year, month);
        } else if (groupBy == DateUtils.GroupType.WEEK || duration.toDays() > DateUtils.GroupValue.WEEK.getValue()) {
            return List.of(year, week);
        } else if (groupBy == DateUtils.GroupType.DAY || duration.toDays() > DateUtils.GroupValue.DAY.getValue()) {
            return List.of(year, month, day);
        } else if (groupBy == DateUtils.GroupType.HOUR || duration.toHours() > DateUtils.GroupValue.HOUR.getValue()) {
            return List.of(year, month, day, hour);
        } else {
            return List.of(year, month, day, hour, minute);
        }
    }

    protected <F extends Enum<F>> SelectConditionStep<Record> select(
        DSLContext context,
        JdbcFilterService filterService,
        Map<String, ? extends ColumnDescriptor<F>> descriptors,
        List<Field<Date>> dateFields,
        Map<F, String> fieldsMapping,
        Table<Record> table,
        String tenantId) {

        return context
            .select(
                Stream.concat(
                    descriptors.entrySet().stream()
                        .map(entry ->
                        {
                            ColumnDescriptor<F> col = entry.getValue();
                            String key = entry.getKey();
                            Field<?> field = columnToField(col, fieldsMapping);
                            if (col.getAgg() != null) {
                                field = filterService.buildAggregation(field, col.getAgg());
                            }
                            return field.as(key);
                        }),
                    dateFields.stream()
                ).toList()
            )
            .from(table)
            .where(this.defaultFilter(tenantId));
    }

    /**
     * Applies the filters from the provided descriptors to the given select condition step.
     * Used in the fetchData() method
     *
     * @param selectConditionStep the select condition step to which the filters will be applied
     * @param jdbcFilterService the service used to apply the filters
     * @param filters the data filter containing the filter conditions
     * @param fieldsMapping a map of field enums to their corresponding database column names
     * @param <F> the type of the fields enum
     * @return the select condition step with the applied filters
     */
    protected <F extends Enum<F>> SelectConditionStep<Record> where(SelectConditionStep<Record> selectConditionStep, JdbcFilterService jdbcFilterService, List<AbstractFilter<F>> filters,
        Map<F, String> fieldsMapping) {
        return jdbcFilterService.addFilters(selectConditionStep, fieldsMapping, filters);
    }

    /**
     * Groups the results of the given select condition step based on the provided descriptors and field mappings.
     * Used in the fetchData() method
     *
     * @param selectConditionStep the select condition step to which the grouping will be applied
     * @param columnsNoDate the data filter containing the column descriptors for grouping
     * @param dateFields the data filter containing the column descriptors for grouping
     * @param fieldsMapping a map of field enums to their corresponding database column names
     * @param <F> the type of the fields enum
     * @return the select having step with the applied grouping
     */
    protected <F extends Enum<F>> SelectHavingStep<Record> groupBy(
        SelectConditionStep<Record> selectConditionStep,
        List<? extends ColumnDescriptor<F>> columnsNoDate,
        List<Field<Date>> dateFields,
        Map<F, String> fieldsMapping) {
        return selectConditionStep.groupBy(
            Stream.concat(
                columnsNoDate.stream()
                    .filter(col -> col.getAgg() == null)
                    .map(col -> field(fieldsMapping.get(col.getField()))),
                dateFields.stream()
            ).toList()
        );
    }

    /**
     * Applies ordering to the given select step based on the provided descriptors.
     * Used in the fetchData() method
     *
     * @param selectHavingStep the select step to which the ordering will be applied
     * @param descriptors the data filter containing the order by information
     * @param <F> the type of the fields enum
     * @return the select step with the applied ordering
     */
    protected <F extends Enum<F>> SelectSeekStepN<Record> orderBy(SelectHavingStep<Record> selectHavingStep, DataFilter<F, ? extends ColumnDescriptor<F>> descriptors) {
        List<SortField<?>> orderFields = ListUtils.emptyOnNull(descriptors.getOrderBy()).stream()
            .map(orderBy ->
            {
                Field<?> field = field(orderBy.getColumn());
                return orderBy.getOrder() == Order.ASC ? field.asc() : field.desc();
            })
            .toList();

        return selectHavingStep.orderBy(orderFields);
    }

    /**
     * Fetches the results of the given select step and applies pagination if a pageable object is provided.
     * Used in the fetchData() method
     *
     * @param selectSeekStep the select step to fetch the results from
     * @param pageable the pageable object containing the pagination information
     * @return the list of fetched results
     */
    protected ArrayListTotal<Map<String, Object>> fetchSeekStep(SelectSeekStepN<Record> selectSeekStep, @Nullable Pageable pageable) {

        int totalCount = DSL.using(selectSeekStep.configuration())
            .fetchCount(selectSeekStep);
        var results = (pageable != null && pageable.getSize() != -1 ? selectSeekStep.limit(pageable.getSize()).offset(pageable.getOffset() - pageable.getSize()) : selectSeekStep).fetch()
            .intoMaps();

        return new ArrayListTotal<>(results, totalCount);
    }

    protected <F extends Enum<F>> Field<?> columnToField(ColumnDescriptor<?> column, Map<F, String> fieldsMapping) {
        return column.getField() != null ? field(fieldsMapping.get(column.getField())) : null;
    }

    protected Condition filter(
        List<QueryFilter> filters,
        String dateColumn,
        Resource resource) {
        if (filters == null || filters.isEmpty()) {
            return DSL.noCondition();
        }
        QueryFilter.validateQueryFilters(filters, resource);
        return andOf(filters, dateColumn);
    }

    private Condition andOf(List<QueryFilter> items, String dateColumn) {
        return items.stream()
            .map(f -> toCondition(f, dateColumn))
            .reduce(DSL.noCondition(), Condition::and);
    }

    private Condition orOf(List<QueryFilter> items, String dateColumn) {
        return items.stream()
            .map(f -> toCondition(f, dateColumn))
            .reduce(DSL.noCondition(), Condition::or);
    }

    private Condition toCondition(QueryFilter filter, String dateColumn) {
        if (filter.isLeaf()) {
            return getConditionOnField(filter.field(), filter.value(), filter.operation(), dateColumn);
        }
        return switch (filter.logical()) {
            case AND -> andOf(filter.children(), dateColumn);
            case OR -> orOf(filter.children(), dateColumn);
        };
    }

    /**
     *
     * @param dateColumn the JDBC column name of the logical date to filter on with {@link io.kestra.core.models.QueryFilter.Field#START_DATE} and/or {@link QueryFilter.Field#END_DATE}
     */
    protected final Condition getConditionOnField(
        QueryFilter.Field field,
        Object value,
        QueryFilter.Op operation,
        @Nullable String dateColumn) {
        if (field.equals(QueryFilter.Field.QUERY)) {
            return handleQuery(value, operation);
        }
        // Handling for Field.STATE
        if (field.equals(QueryFilter.Field.STATE)) {

            return generateStateCondition(value, operation);
        }
        // Handle Field.CHILD_FILTER
        if (field.equals(QueryFilter.Field.CHILD_FILTER)) {
            return handleChildFilter(value, operation);
        }
        // Handling for Field.LEVEL
        if (field.equals(QueryFilter.Field.LEVEL)) {
            return handleLevelField(value, operation);
        }
        // Handling for Field.ATTEMPT_NUMBER — integer column, URL value arrives as String
        // and Postgres won't auto-coerce '1' to integer. Parse before binding.
        if (field.equals(QueryFilter.Field.ATTEMPT_NUMBER)) {
            return handleAttemptNumberField(value, operation);
        }

        // Special handling for START_DATE and END_DATE
        if (field == QueryFilter.Field.START_DATE || field == QueryFilter.Field.END_DATE || field == QueryFilter.Field.UPDATED) {
            if (dateColumn == null) {
                throw new InvalidQueryFiltersException("When creating filtering on START_DATE and/or END_DATE, dateColumn is required but was null");
            }
            return getDateCondition(value, operation, dateColumn);
        }

        if (field == QueryFilter.Field.CREATED) {
            return createdCondition(value, operation, dateColumn);
        }

        if (field == QueryFilter.Field.ENABLED) {
            return getEnabledCondition(value, operation);
        }

        if (field == QueryFilter.Field.INSTANCE_OWNER) {
            return getInstanceOwnerCondition(value, operation);
        }

        if (field == QueryFilter.Field.STATUS) {
            return statusCondition(value, operation);
        }
        if (field == QueryFilter.Field.GROUP) {
            return groupCondition(value, operation);
        }

        if (field == QueryFilter.Field.NAME) {
            return nameCondition(value, operation);
        }

        if (field == QueryFilter.Field.TAGS) {
            return tagsCondition(value, operation);
        }

        if (field == QueryFilter.Field.ASSIGNEE) {
            return assigneeCondition(value, operation);
        }

        if (field == QueryFilter.Field.EXPIRATION_DATE) {
            return getDateCondition(value, operation, QueryFilter.Field.EXPIRATION_DATE.name().toLowerCase(Locale.ROOT));
        }

        if (field == QueryFilter.Field.SCOPE) {
            return applyScopeCondition(value, operation);
        }

        if (field.equals(QueryFilter.Field.LABELS)) {
            if (value instanceof Map<?, ?> map) {
                return findLabelCondition(Either.left(map), operation);
            } else if (value instanceof String string) {
                if (!SCALAR_LABEL_OPS.contains(operation)) {
                    throw new InvalidQueryFiltersException(
                        "Operation %s on the labels field requires a label key, as in filters[labels][%s][<key>]=<value>. Operations supported without a key are %s.".formatted(
                            operation, operation, SCALAR_LABEL_OPS
                        )
                    );
                }
                return findLabelCondition(Either.right(string), operation);
            } else {
                throw new InvalidQueryFiltersException("Label field value must be instance of Map or String");
            }
        }

        if (field == QueryFilter.Field.TRIGGER_STATE) {
            return applyTriggerStateCondition(value, operation);
        }

        if (QueryFilter.Field.METADATA == field) {
            return findMetadataCondition((Map<?, ?>) value, operation);
        }

        if (QueryFilter.Field.ASSET_EXPIRY == field) {
            return assetExpiryCondition(value, operation);
        }

        if (field == QueryFilter.Field.TYPE) {
            return typeCondition(value, operation);
        }

        if (field == QueryFilter.Field.TAGS) {
            return tagsCondition(value, operation);
        }

        if (field == QueryFilter.Field.RESOURCES) {
            return resourceTypesCondition(value, operation);
        }

        if (field == QueryFilter.Field.DETAILS) {
            return detailsCondition(value, operation);
        }

        if (field == QueryFilter.Field.TAGS) {
            return tagsCondition(value, operation);
        }

        if (field == QueryFilter.Field.LOCKED) {
            return lockedCondition(value, operation);
        }

        if (field == QueryFilter.Field.LAST_TRIGGERED_DATE) {
            return lastTriggeredDateCondition(value, operation);
        }

        if (field == QueryFilter.Field.NEXT_EXECUTION_DATE) {
            return nextExecutionDateCondition(value, operation);
        }

        if (field == QueryFilter.Field.TIME_RANGE) {
            return timeRangeCondition(value, operation);
        }

        if (field == QueryFilter.Field.OPERATION_ID || field == QueryFilter.Field.OPERATION_OUTCOME) {
            Condition leaf = notificationItemCorrelation().and(notificationItemLeafCondition(field, value, operation));
            return DSL.exists(DSL.selectOne().from(NOTIFICATION_ITEMS_TABLE).where(leaf));
        }

        return defaultHandlers(field, value, operation);
    }

    protected Condition defaultHandlers(
        QueryFilter.Field field,
        Object value,
        QueryFilter.Op operation) {
        org.jooq.Field<Object> column = getColumn(field);
        org.jooq.Field<Object> searchColumn = field == QueryFilter.Field.TAGS ? column : CaseInsensitiveSearch.of(column);

        // Default handling for other fields
        return switch (operation) {
            case EQUALS -> {
                Object v = primitiveOrToString(value);
                yield v == null ? column.isNull() : column.eq(v);
            }
            case NOT_EQUALS -> {
                Object v = primitiveOrToString(value);
                yield v == null ? column.isNotNull() : column.ne(v);
            }
            case GREATER_THAN -> {
                if (value == null) {
                    throw new InvalidQueryFiltersException("GREATER_THAN operation requires a non-null value");
                }
                yield column.greaterThan(value);
            }
            case LESS_THAN -> {
                if (value == null) {
                    throw new InvalidQueryFiltersException("LESS_THAN operation requires a non-null value");
                }
                yield column.lessThan(value);
            }
            case IN -> {
                if (value == null) {
                    throw new InvalidQueryFiltersException("IN operation requires a non-null value");
                }
                yield column.in(ListUtils.convertToListString(value));
            }
            case NOT_IN -> {
                if (value == null) {
                    throw new InvalidQueryFiltersException("NOT_IN operation requires a non-null value");
                }
                yield column.notIn(ListUtils.convertToListString(value));
            }
            case STARTS_WITH -> {
                String s = requireStringValue(value, "STARTS_WITH");
                yield searchColumn.startsWith(s);
            }
            case ENDS_WITH -> {
                String s = requireStringValue(value, "ENDS_WITH");
                yield searchColumn.endsWith(s);
            }
            case CONTAINS -> {
                String s = requireStringValue(value, "CONTAINS");
                yield searchColumn.contains(s);
            }
            case REGEX -> {
                String s = requireStringValue(value, "REGEX");
                yield column.likeRegex(s);
            }
            case PREFIX -> {
                String s = requireStringValue(value, "PREFIX");
                yield column.eq(s)
                    .or(column.startsWith(s + "."));
            }
            default -> throw new InvalidQueryFiltersException("Unsupported operation: " + operation);
        };
    }

    private static String requireStringValue(Object value, String operationName) {
        if (value == null) {
            throw new InvalidQueryFiltersException(operationName + " operation requires a non-null string value");
        }
        if (value instanceof List<?>) {
            throw new InvalidQueryFiltersException(operationName + " operation requires a string value, got a List");
        }
        return primitiveOrToString(value).toString();
    }

    private Condition getDateCondition(Object value, Op operation, String dateColumn) {
        OffsetDateTime dateTime = TypeConverter.toZonedDateTime(value).toOffsetDateTime();
        return applyDateCondition(dateTime, operation, dateColumn);
    }

    protected static Object primitiveOrToString(Object o) {
        if (o == null)
            return null;

        if (
            o instanceof Boolean
                || o instanceof Number
                || o instanceof Character
                || o instanceof String
        ) {
            return o;
        }

        return o.toString();
    }

    protected Name getColumnName(QueryFilter.Field field) {
        return DSL.quotedName(field.name().toLowerCase(Locale.ROOT));
    }

    protected org.jooq.Field<Object> getColumn(QueryFilter.Field field) {
        return DSL.field(getColumnName(field));
    }

    /**
     * A table-qualified column reference where the table part is unquoted (matching an
     * unqualified {@code DSL.table(String)}) and the column part is quoted (matching how every
     * column is declared in these tables' migrations).
     */
    private static <T> Field<T> qualifiedColumn(String table, String column, Class<T> type) {
        return DSL.field(DSL.unquotedName(table).append(DSL.quotedName(column)), type);
    }

    /**
     * {@code notification_items.resource_id = executions.key}, correlating a subquery against
     * {@code notification_items} to the outer {@code executions} row being filtered.
     */
    static Condition notificationItemCorrelation() {
        Field<String> resourceId = qualifiedColumn("notification_items", "resource_id", String.class);
        Field<String> executionKey = qualifiedColumn("executions", "key", String.class);
        return resourceId.eq(executionKey);
    }

    /**
     * Builds an {@code EQUALS} condition on {@code notification_items.operation_id}/{@code outcome}
     * (correlation not included — see {@link #notificationItemCorrelation()}). Used both standalone
     * (see {@link #getConditionOnField}) and combined by {@code AbstractJdbcExecutionRepository} when
     * both fields are filtered together.
     */
    static Condition notificationItemLeafCondition(QueryFilter.Field field, Object value, QueryFilter.Op operation) {
        if (operation != QueryFilter.Op.EQUALS) {
            throw new InvalidQueryFiltersException("Unsupported operation for " + field + ": " + operation);
        }
        String column = field == QueryFilter.Field.OPERATION_ID ? "operation_id" : "outcome";
        Field<String> notificationColumn = qualifiedColumn("notification_items", column, String.class);
        return notificationColumn.eq((String) primitiveOrToString(value));
    }

    /**
     * {@code notification_items.resource_id}, selected to build an {@code IN} subquery against
     * the outer {@code executions.key}; see
     * {@link AbstractJdbcExecutionRepository#combinedNotificationItemCondition}.
     */
    static Field<String> notificationItemResourceIdField() {
        return qualifiedColumn("notification_items", "resource_id", String.class);
    }

    protected Condition findQueryCondition(String query) {
        throw new InvalidQueryFiltersException("Unsupported operation: ");
    }

    public Condition findLabelCondition(Either<Map<?, ?>, String> value, QueryFilter.Op operation) {
        throw new InvalidQueryFiltersException("Unsupported operation: " + operation);
    }

    protected Condition findMetadataCondition(Map<?, ?> metadata, QueryFilter.Op operation) {
        throw new InvalidQueryFiltersException("Unsupported operation: " + operation);
    }

    protected Condition assetExpiryCondition(Object value, QueryFilter.Op operation) {
        throw new InvalidQueryFiltersException("Unsupported field: ASSET_EXPIRY");
    }

    protected Condition getEnabledCondition(Object value, Op operation) {
        return defaultHandlers(QueryFilter.Field.ENABLED, value, operation);
    }

    protected Condition getInstanceOwnerCondition(Object value, Op operation) {
        throw new InvalidQueryFiltersException("getInstanceOwnerCondition must be overridden for JSONB-backed instanceOwner field");
    }

    protected Condition tagsCondition(Object value, QueryFilter.Op operation) {
        return defaultHandlers(QueryFilter.Field.TAGS, value, operation);
    }

    protected Condition assigneeCondition(Object value, QueryFilter.Op operation) {
        return defaultHandlers(QueryFilter.Field.ASSIGNEE, value, operation);
    }

    // Generate the condition for Field.STATE
    @SuppressWarnings("unchecked")
    protected Condition generateStateCondition(Object value, QueryFilter.Op operation) {
        List<State.Type> stateList = switch (value) {
            case List<?> list when !list.isEmpty() && list.getFirst() instanceof State.Type -> (List<State.Type>) list;
            case List<?> list -> list.stream().map(item -> State.Type.valueOf(item.toString())).toList();
            case State.Type state -> List.of(state);
            case String state -> List.of(State.Type.valueOf(state));
            default ->
                throw new InvalidQueryFiltersException("Field 'state' requires a State.Type or List<State.Type> value");
        };

        return switch (operation) {
            case IN, EQUALS -> statesFilter(stateList);
            case NOT_IN, NOT_EQUALS -> DSL.not(statesFilter(stateList));
            default -> throw new InvalidQueryFiltersException("Unsupported operation for State.Type: " + operation);
        };
    }

    protected Condition lockedCondition(Object value, QueryFilter.Op operation) {
        throw new InvalidQueryFiltersException("Unsupported field: LOCKED");
    }

    protected Condition lastTriggeredDateCondition(Object value, QueryFilter.Op operation) {
        throw new InvalidQueryFiltersException("Unsupported field: LAST_TRIGGERED_DATE");
    }

    protected Condition nextExecutionDateCondition(Object value, QueryFilter.Op operation) {
        throw new InvalidQueryFiltersException("Unsupported field: NEXT_EXECUTION_DATE");
    }

    protected Condition timeRangeCondition(Object value, QueryFilter.Op operation) {
        throw new InvalidQueryFiltersException("Unsupported field: TIME_RANGE");
    }

    protected Condition createdCondition(Object value, QueryFilter.Op operation, @Nullable String dateColumn) {
        if (dateColumn == null) {
            throw new InvalidQueryFiltersException("When filtering on CREATED, dateColumn is required but was null");
        }
        return getDateCondition(value, operation, dateColumn);
    }

    protected Condition statusCondition(Object value, QueryFilter.Op operation) {
        return defaultHandlers(QueryFilter.Field.STATUS, value, operation);
    }

    protected Condition groupCondition(Object value, QueryFilter.Op operation) {
        throw new InvalidQueryFiltersException("Unsupported operation: " + operation);
    }

    protected Condition nameCondition(Object value, QueryFilter.Op operation) {
        return defaultHandlers(QueryFilter.Field.NAME, value, operation);
    }

    protected Condition typeCondition(Object value, QueryFilter.Op operation) {
        return defaultHandlers(QueryFilter.Field.TYPE, value, operation);
    }

    protected Condition resourceTypesCondition(Object value, QueryFilter.Op operation) {
        return defaultHandlers(QueryFilter.Field.RESOURCES, value, operation);
    }

    protected Condition detailsCondition(Object value, QueryFilter.Op operation) {
        return defaultHandlers(QueryFilter.Field.DETAILS, value, operation);
    }

    protected Condition statesFilter(List<State.Type> state) {
        return field("state_current")
            .in(state.stream().map(Enum::name).toList());
    }

    private Condition handleQuery(Object value, QueryFilter.Op operation) {
        Condition condition = findQueryCondition(value.toString());

        return switch (operation) {
            case EQUALS -> condition;
            case NOT_EQUALS -> condition.not();
            default -> throw new InvalidQueryFiltersException("Unsupported operation for QUERY field: " + operation);
        };
    }

    // Handle CHILD_FILTER field logic
    private Condition handleChildFilter(Object value, Op operation) {
        ChildFilter childFilter = (value instanceof String val) ? ChildFilter.valueOf(val) : (ChildFilter) value;

        return switch (operation) {
            case EQUALS -> childFilter.equals(ChildFilter.CHILD) ? field("trigger_execution_id").isNotNull() : field("trigger_execution_id").isNull();
            case NOT_EQUALS -> childFilter.equals(ChildFilter.CHILD) ? field("trigger_execution_id").isNull() : field("trigger_execution_id").isNotNull();
            default -> throw new InvalidQueryFiltersException("Unsupported operation for child filter field: " + operation);
        };
    }

    private Condition handleLevelField(Object value, QueryFilter.Op operation) {
        return switch (operation) {
            case GREATER_THAN_OR_EQUAL_TO -> levelsCondition(LogEntry.findLevelsByMin(toLevel(value)));
            case LESS_THAN_OR_EQUAL_TO -> levelsCondition(LogEntry.findLevelsByMax(toLevel(value)));
            case IN -> levelsCondition(toLevelList(value));
            case NOT_IN -> notLevelsCondition(toLevelList(value));
            default -> throw new InvalidQueryFiltersException(
                "Unsupported operation for LEVEL: " + operation
            );
        };
    }

    private static Level toLevel(Object value) {
        return value instanceof Level level ? level : Level.valueOf((String) value);
    }

    private static List<Level> toLevelList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(AbstractJdbcRepository::toLevel).toList();
        }
        return List.of(toLevel(value));
    }

    protected Condition levelsCondition(List<Level> levels) {
        return field("level").in(levels.stream().map(level -> level.name()).toList());
    }

    protected Condition notLevelsCondition(List<Level> levels) {
        return field("level").notIn(levels.stream().map(level -> level.name()).toList());
    }

    protected Condition handleAttemptNumberField(Object value, QueryFilter.Op operation) {
        Name columnName = getColumnName(QueryFilter.Field.ATTEMPT_NUMBER);
        return switch (operation) {
            case EQUALS -> DSL.field(columnName).eq(TypeConverter.toInteger(value));
            case NOT_EQUALS -> DSL.field(columnName).ne(TypeConverter.toInteger(value));
            case IN -> DSL.field(columnName).in(toIntegerList(value));
            case NOT_IN -> DSL.field(columnName).notIn(toIntegerList(value));
            default -> throw new InvalidQueryFiltersException(
                "Unsupported operation for ATTEMPT_NUMBER: " + operation
            );
        };
    }

    private static List<Integer> toIntegerList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(TypeConverter::toInteger).toList();
        }
        return List.of(TypeConverter.toInteger(value));
    }

    Condition applyDateCondition(OffsetDateTime dateTime, QueryFilter.Op operation, String fieldName) {
        return switch (operation) {
            case LESS_THAN -> field(fieldName).lessThan(dateTime);
            case LESS_THAN_OR_EQUAL_TO -> field(fieldName).lessOrEqual(dateTime);
            case GREATER_THAN -> field(fieldName).greaterThan(dateTime);
            case GREATER_THAN_OR_EQUAL_TO -> field(fieldName).greaterOrEqual(dateTime);
            case EQUALS -> field(fieldName).eq(dateTime);
            case NOT_EQUALS -> field(fieldName).ne(dateTime);
            default ->
                throw new InvalidQueryFiltersException("Unsupported operation for date condition: " + operation);
        };
    }

    private Condition applyScopeCondition(Object value, QueryFilter.Op operation) {
        List<FlowScope> flowScopes = Enums.fromList(value, FlowScope.class);
        String systemNamespace = this.systemFlowsConfiguration.namespace();

        return switch (operation) {
            case EQUALS, NOT_EQUALS -> {
                if (flowScopes.size() > 1) {
                    throw new InvalidQueryFiltersException("Only one scope can be used at a time with " + operation);
                }
                FlowScope scope = flowScopes.getFirst();
                yield switch (operation) {
                    case EQUALS -> FlowScope.USER.equals(scope) ? field("namespace").ne(systemNamespace) : field("namespace").eq(systemNamespace);
                    case NOT_EQUALS -> FlowScope.USER.equals(scope) ? field("namespace").eq(systemNamespace) : field("namespace").ne(systemNamespace);
                    default -> throw new InvalidQueryFiltersException("Unreachable");
                };
            }
            case IN -> {
                boolean includesUser = flowScopes.contains(FlowScope.USER);
                boolean includesSystem = flowScopes.contains(FlowScope.SYSTEM);
                if (includesUser && includesSystem)
                    yield DSL.noCondition();
                else if (includesUser)
                    yield field("namespace").ne(systemNamespace);
                else
                    yield field("namespace").eq(systemNamespace);
            }
            case NOT_IN -> {
                boolean excludesUser = flowScopes.contains(FlowScope.USER);
                boolean excludesSystem = flowScopes.contains(FlowScope.SYSTEM);
                if (excludesUser && excludesSystem)
                    yield DSL.falseCondition();
                else if (excludesUser)
                    yield field("namespace").eq(systemNamespace);
                else
                    yield field("namespace").ne(systemNamespace);
            }
            default -> throw new InvalidQueryFiltersException("Unsupported operation for SCOPE: " + operation);
        };
    }

    private Condition applyTriggerStateCondition(Object value, QueryFilter.Op operation) {
        String triggerState = value.toString();
        Boolean isDisabled = switch (triggerState) {
            case "disabled" -> true;
            case "enabled" -> false;
            default -> null;
        };
        if (isDisabled == null) {
            return DSL.noCondition();
        }
        // A trigger is off for the user when either its runtime flag or its flow definition disables it,
        // so both have to be read here: `disabled` holds only the runtime one.
        Condition disabled = field("disabled", Boolean.class).isTrue()
            .or(field("source_disabled", Boolean.class).isTrue());

        boolean matchesDisabled = switch (operation) {
            case EQUALS -> isDisabled;
            case NOT_EQUALS -> !isDisabled;
            default -> throw new InvalidQueryFiltersException("Unsupported operation for Trigger State: " + operation);
        };
        return matchesDisabled ? disabled : DSL.not(disabled);
    }

    protected Field<Date> formatDateField(String dateField, DateUtils.GroupType groupType) {
        throw new UnsupportedOperationException("formatDateField() not implemented");
    }

    protected <F extends Enum<F>> List<Field<Date>> generateDateFields(
        DataFilter<F, ? extends ColumnDescriptor<F>> descriptors,
        Map<F, String> fieldsMapping,
        ZonedDateTime startDate,
        ZonedDateTime endDate,
        Set<F> dateFields,
        @Nullable DateUtils.GroupType groupType) {
        return descriptors.getColumns().entrySet().stream()
            .filter(entry -> entry.getValue().getAgg() == null && dateFields.contains(entry.getValue().getField()))
            .map(entry ->
            {
                Duration duration = Duration.between(startDate, endDate == null ? ZonedDateTime.now() : endDate);
                DateUtils.GroupType effectiveGroupType = groupType != null ? groupType : DateUtils.groupByType(duration);
                return formatDateField(fieldsMapping.get(entry.getValue().getField()), effectiveGroupType).as(entry.getKey());
            })
            .toList();

    }
}