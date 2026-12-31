package io.kestra.core.services;

import java.io.IOException;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.dashboards.AggregationType;
import io.kestra.core.models.dashboards.ColumnDescriptor;
import io.kestra.core.models.dashboards.DataFilter;
import io.kestra.core.models.dashboards.DataFilterKPI;
import io.kestra.core.models.dashboards.charts.DataChart;
import io.kestra.core.models.dashboards.charts.DataChartKPI;
import io.kestra.core.repositories.ArrayListTotal;
import io.kestra.core.repositories.QueryBuilderInterface;
import io.kestra.core.utils.MapUtils;
import io.kestra.plugin.core.dashboard.chart.Table;
import io.kestra.plugin.core.dashboard.chart.kpis.KpiOption;
import io.kestra.plugin.core.dashboard.data.Executions;

import io.micronaut.data.model.Pageable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import static io.kestra.core.utils.MathUtils.roundDouble;

/**
 * Computes the data behind a dashboard chart by dispatching to the {@link QueryBuilderInterface}
 * that handles the chart's underlying entity, and is therefore independent of the backend those
 * query builders are implemented against.
 */
@Singleton
public class ChartDataService {
    /** Row key that a {@link Table} chart on {@link Executions} data with an {@code ID} column gets, holding the {@code namespace} and {@code flowId} the execution's page is addressed by. */
    public static final String EXECUTION_LINK_KEY = "_execution";

    private final List<QueryBuilderInterface<?>> queryBuilders;
    private final Map<Class<? extends QueryBuilderInterface<?>>, QueryBuilderInterface<?>> queryBuilderByRepositoryClass = new ConcurrentHashMap<>();

    @Inject
    public ChartDataService(List<QueryBuilderInterface<?>> queryBuilders) {
        this.queryBuilders = Objects.requireNonNull(queryBuilders, "queryBuilders must not be null");
    }

    public <F extends Enum<F>> ArrayListTotal<Map<String, Object>> generate(
        String tenantId,
        DataChart<?, DataFilter<F, ? extends ColumnDescriptor<F>>> dataChart,
        ZonedDateTime startDate,
        ZonedDateTime endDate,
        Pageable pageable
    ) throws IOException {
        if (dataChart instanceof Table<?, ?> && dataChart.getData() instanceof Executions<?> executions && MapUtils.emptyOnNull(executions.getColumns()).values().stream()
            .anyMatch(column -> column.getField() == Executions.Fields.ID && column.getAgg() == null)) {
            return generateWithExecutionLinks(tenantId, executions, startDate, endDate, pageable);
        }

        return this.<F>queryBuilder(dataChart.getData().repositoryClass())
            .fetchData(tenantId, dataChart.getData(), startDate, endDate, pageable);
    }

    /**
     * Counts the executions a chart on {@link Executions} data covers, grouped by state, grouped by state in the repository instead of fetching the rows.
     * The chart's own {@code where} and the dashboard filters apply, so the counts match the rows the chart shows
     * for each state.
     *
     * @return the number of executions per state name, without an entry for a state that has none
     * @throws IllegalArgumentException if the chart is not on {@link Executions} data
     */
    public Map<String, Long> generateStateCounts(
        String tenantId,
        DataChart<?, ?> dataChart,
        List<QueryFilter> filters,
        ZonedDateTime startDate,
        ZonedDateTime endDate,
        Duration queryTimeout
    ) throws IOException {
        if (!(dataChart.getData() instanceof Executions<?> executions)) {
            throw new IllegalArgumentException("Only a chart on Executions data can be counted by state.");
        }

        Executions<ColumnDescriptor<Executions.Fields>> countData = Executions.<ColumnDescriptor<Executions.Fields>> builder()
            .type(executions.getType())
            .columns(Map.of(
                "state", ColumnDescriptor.<Executions.Fields> builder().field(Executions.Fields.STATE).build(),
                "total", ColumnDescriptor.<Executions.Fields> builder().agg(AggregationType.COUNT).build()
            ))
            .where(executions.getWhere())
            .build();
        countData.updateWhereWithGlobalFilters(filters, startDate, endDate);
        countData.setQueryTimeout(queryTimeout);

        return this.<Executions.Fields>queryBuilder(countData.repositoryClass())
            .fetchData(tenantId, countData, startDate, endDate, null)
            .stream()
            .collect(Collectors.toMap(
                row -> String.valueOf(row.get("state")),
                row -> ((Number) row.get("total")).longValue(),
                Long::sum
            ));
    }

    public <F extends Enum<F>> List<Map<String, Object>> generateKPI(
        String tenantId,
        DataChartKPI<?, DataFilterKPI<F, ? extends ColumnDescriptor<F>>> dataChart,
        ZonedDateTime startDate,
        ZonedDateTime endDate
    ) throws IOException {
        QueryBuilderInterface<F> queryBuilder = this.queryBuilder(dataChart.getData().repositoryClass());

        Double filteredValue = queryBuilder.fetchValue(tenantId, dataChart.getData(), startDate, endDate, dataChart.getData().getNumerator() != null);

        if (dataChart.getChartOptions() != null && dataChart.getChartOptions().getNumberType().equals(KpiOption.NumberType.PERCENTAGE)) {
            Double totalValue = queryBuilder.fetchValue(tenantId, dataChart.getData(), startDate, endDate, false);
            if (totalValue == null || totalValue == 0) {
                return List.of(Map.of("value", 0.0));
            }
            double percentageValue = (filteredValue / totalValue) * 100;
            return List.of(Map.of("value", roundDouble(percentageValue, 2)));
        }

        return List.of(Map.of("value", roundDouble(filteredValue, 2)));
    }

    /** An execution id is unique, so also grouping by its namespace and flow id returns the same rows. */
    @SuppressWarnings("unchecked")
    private ArrayListTotal<Map<String, Object>> generateWithExecutionLinks(
        String tenantId,
        Executions<?> executions,
        ZonedDateTime startDate,
        ZonedDateTime endDate,
        Pageable pageable
    ) throws IOException {
        Map<String, ColumnDescriptor<Executions.Fields>> columns = new LinkedHashMap<>(executions.getColumns());
        List<String> addedKeys = new ArrayList<>();
        String namespaceKey = plainColumnKey(columns, Executions.Fields.NAMESPACE, addedKeys);
        String flowIdKey = plainColumnKey(columns, Executions.Fields.FLOW_ID, addedKeys);
        Executions<ColumnDescriptor<Executions.Fields>> query = ((Executions<ColumnDescriptor<Executions.Fields>>) executions).toBuilder().columns(columns).build();

        return this.<Executions.Fields>queryBuilder(query.repositoryClass())
            .fetchData(tenantId, query, startDate, endDate, pageable)
            .map(row -> {
                Map<String, Object> linked = new LinkedHashMap<>(row);
                addedKeys.forEach(linked::remove);
                Object namespace = row.get(namespaceKey);
                Object flowId = row.get(flowIdKey);
                if (namespace != null && flowId != null) {
                    linked.put(EXECUTION_LINK_KEY, Map.of("namespace", namespace, "flowId", flowId));
                }
                return linked;
            });
    }

    /** A declared column is reused rather than queried twice, since Elasticsearch rejects a field selected twice. */
    private static String plainColumnKey(Map<String, ColumnDescriptor<Executions.Fields>> columns, Executions.Fields field, List<String> addedKeys) {
        return columns.entrySet().stream()
            .filter(entry -> entry.getValue().getField() == field && entry.getValue().getAgg() == null)
            .map(Map.Entry::getKey)
            .findFirst()
            .orElseGet(() -> {
                String key = "_" + field.name();
                while (columns.containsKey(key)) {
                    key = "_" + key;
                }
                columns.put(key, ColumnDescriptor.<Executions.Fields>builder().field(field).build());
                addedKeys.add(key);
                return key;
            });
    }

    @SuppressWarnings("unchecked")
    private <F extends Enum<F>> QueryBuilderInterface<F> queryBuilder(Class<? extends QueryBuilderInterface<F>> repositoryClass) {
        return (QueryBuilderInterface<F>) queryBuilderByRepositoryClass.computeIfAbsent(
            repositoryClass,
            clazz -> queryBuilders
                .stream()
                .filter(builder -> clazz.isAssignableFrom(builder.getClass()))
                .findFirst()
                .orElseThrow(() -> new UnsupportedOperationException("Cannot compute the chart data: no query builder is registered for '%s'.".formatted(clazz.getName())))
        );
    }
}
