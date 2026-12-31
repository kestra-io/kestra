package io.kestra.core.services;

import java.io.IOException;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.dashboards.ChartQuery;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.dashboards.charts.Chart;
import io.kestra.core.models.dashboards.charts.DataChart;
import io.kestra.core.models.dashboards.charts.DataChartKPI;
import io.kestra.core.repositories.ArrayListTotal;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.serializers.YamlParser;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.core.dashboard.chart.KPI;
import io.kestra.plugin.core.dashboard.data.Logs;
import io.kestra.plugin.core.dashboard.data.LogsKPI;

import io.micronaut.data.model.Pageable;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The aggregation each chart resolves to is built per backend, so every backend runs these.
 */
@KestraTest
public abstract class AbstractChartDataServiceTest {

    @Inject
    protected ChartDataService chartDataService;

    @Inject
    protected ExecutionRepositoryInterface executionRepository;

    private final String tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void shouldReturnRowsWhenGeneratingADataChart() throws IOException {
        DataChart chart = (DataChart) YamlParser.parse("""
                             id: table_logs
                             type: io.kestra.plugin.core.dashboard.chart.Table
                             chartOptions:
                               displayName: Log count by level for filtered namespace
                             data:
                               type: io.kestra.plugin.core.dashboard.data.Logs
                               columns:
                                 level:
                                   field: LEVEL
                                   agg: COUNT
                               where:
                                 - field: NAMESPACE
                                   type: IN
                                   values:
                                     - dev_graph
                                     - prod_graph
            """, Chart.class);

        ArrayListTotal<Map<String, Object>> result = chartDataService.generate(chart, new ChartQuery(tenant, List.of(), ZonedDateTime.now().minusDays(30), ZonedDateTime.now(), Pageable.UNPAGED));

        assertThat(result).isNotNull();
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void shouldIgnoreUnsupportedGlobalFilterOnLogsChart() throws IOException {
        DataChart chart = (DataChart) YamlParser.parse("""
            id: table_logs
            type: io.kestra.plugin.core.dashboard.chart.Table
            data:
              type: io.kestra.plugin.core.dashboard.data.Logs
              columns:
                level:
                  field: LEVEL
                  agg: COUNT
            """, Chart.class);
        List<QueryFilter> globalFilters = List.of(
            QueryFilter.builder().field(QueryFilter.Field.STATE).operation(QueryFilter.Op.EQUALS).value(State.Type.SUCCESS).build()
        );

        ArrayListTotal<Map<String, Object>> result = chartDataService
            .generate(chart, new ChartQuery(tenant, globalFilters, ZonedDateTime.now().minusDays(1), ZonedDateTime.now(), Pageable.UNPAGED));

        assertThat(result).isNotNull();
        assertThat(((Logs<?>) chart.getData()).ignoredGlobalFilterFields(globalFilters)).containsExactly(QueryFilter.Field.STATE);

        DataChartKPI kpi = YamlParser.parse("""
            id: kpi_logs
            type: io.kestra.plugin.core.dashboard.chart.KPI
            data:
              type: io.kestra.plugin.core.dashboard.data.LogsKPI
              columns:
                field: LEVEL
                agg: COUNT
            """, KPI.class);

        List<Map<String, Object>> kpiResult = chartDataService
            .generateKPI(kpi, new ChartQuery(tenant, globalFilters, ZonedDateTime.now().minusDays(1), ZonedDateTime.now(), null));

        assertThat(kpiResult).isNotEmpty();
        assertThat(((LogsKPI<?>) kpi.getData()).ignoredGlobalFilterFields(globalFilters)).containsExactly(QueryFilter.Field.STATE);
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void shouldReturnAValueWhenGeneratingAKpiChart() throws Exception {
        DataChartKPI chart = YamlParser.parse("""
                    id: KPI_SUCCESS_PERCENTAGE
                    type: io.kestra.plugin.core.dashboard.chart.KPI
                    chartOptions:
                      displayName: Success Ratio
                      numberType: PERCENTAGE
                      width: 3
                    data:
                      type: io.kestra.plugin.core.dashboard.data.ExecutionsKPI
                      columns:
                        field: FLOW_ID
                        agg: COUNT
                      numerator:
                        - field: STATE
                          type: IN
                          values:
                            - SUCCESS
                      where:
                        - field: NAMESPACE
                          type: EQUAL_TO
                          value: "company.team"
            """, KPI.class);

        List<Map<String, Object>> result = chartDataService.generateKPI(chart, new ChartQuery(tenant, List.of(), ZonedDateTime.now().minusDays(30), ZonedDateTime.now(), null));

        assertThat(result).isNotEmpty();
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void shouldLinkEveryExecutionOfATableWithoutItsFlowColumn() throws IOException {
        String namespace = TestsUtils.randomNamespace();
        Execution first = saveExecution(namespace, "first_flow");
        Execution second = saveExecution(namespace + ".child", "second_flow");
        DataChart chart = (DataChart) YamlParser.parse("""
            id: executions
            type: io.kestra.plugin.core.dashboard.chart.Table
            data:
              type: io.kestra.plugin.core.dashboard.data.Executions
              columns:
                id:
                  field: ID
                namespace:
                  field: NAMESPACE
                state:
                  field: STATE
              where:
                - field: NAMESPACE
                  type: STARTS_WITH
                  value: "%s"
            """.formatted(namespace), Chart.class);

        ArrayListTotal<Map<String, Object>> result = chartDataService.generate(chart, new ChartQuery(tenant, List.of(), ZonedDateTime.now().minusDays(1), null, Pageable.UNPAGED));

        assertThat(result.getTotal()).isEqualTo(2);
        assertThat(result).allSatisfy(row -> assertThat(row).containsOnlyKeys("id", "namespace", "state", ChartDataService.EXECUTION_LINK_KEY));
        assertThat(result).extracting(row -> row.get(ChartDataService.EXECUTION_LINK_KEY)).containsExactlyInAnyOrder(
            Map.of("namespace", first.getNamespace(), "flowId", first.getFlowId()),
            Map.of("namespace", second.getNamespace(), "flowId", second.getFlowId())
        );
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void shouldLinkExecutionsFromTheDeclaredFlowColumns() throws IOException {
        String namespace = TestsUtils.randomNamespace();
        Execution execution = saveExecution(namespace, "a_flow");
        DataChart chart = (DataChart) YamlParser.parse("""
            id: executions_with_flow
            type: io.kestra.plugin.core.dashboard.chart.Table
            data:
              type: io.kestra.plugin.core.dashboard.data.Executions
              columns:
                id:
                  field: ID
                ns:
                  field: NAMESPACE
                flow:
                  field: FLOW_ID
              where:
                - field: NAMESPACE
                  type: EQUAL_TO
                  value: "%s"
            """.formatted(namespace), Chart.class);

        ArrayListTotal<Map<String, Object>> result = chartDataService.generate(chart, new ChartQuery(tenant, List.of(), ZonedDateTime.now().minusDays(1), null, Pageable.UNPAGED));

        assertThat(result).singleElement().satisfies(row -> {
            assertThat(row).containsOnlyKeys("id", "ns", "flow", ChartDataService.EXECUTION_LINK_KEY);
            assertThat(row).containsEntry("ns", namespace).containsEntry("flow", "a_flow");
            assertThat(row.get(ChartDataService.EXECUTION_LINK_KEY)).isEqualTo(Map.of("namespace", namespace, "flowId", execution.getFlowId()));
        });
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void shouldNotLinkACountOfExecutionIds() throws IOException {
        String namespace = TestsUtils.randomNamespace();
        saveExecution(namespace, "a_flow");
        saveExecution(namespace, "a_flow");
        DataChart chart = (DataChart) YamlParser.parse("""
            id: executions_per_namespace
            type: io.kestra.plugin.core.dashboard.chart.Table
            data:
              type: io.kestra.plugin.core.dashboard.data.Executions
              columns:
                namespace:
                  field: NAMESPACE
                total:
                  field: ID
                  agg: COUNT
              where:
                - field: NAMESPACE
                  type: EQUAL_TO
                  value: "%s"
            """.formatted(namespace), Chart.class);

        ArrayListTotal<Map<String, Object>> result = chartDataService.generate(chart, new ChartQuery(tenant, List.of(), ZonedDateTime.now().minusDays(1), null, Pageable.UNPAGED));

        assertThat(result).singleElement().satisfies(row -> {
            assertThat(row).containsOnlyKeys("namespace", "total");
            assertThat(((Number) row.get("total")).longValue()).isEqualTo(2L);
        });
    }

    private Execution saveExecution(String namespace, String flowId) {
        return executionRepository.save(
            Execution.builder()
                .tenantId(tenant)
                .id(IdUtils.create())
                .namespace(namespace)
                .flowId(flowId)
                .state(new State())
                .build()
        );
    }
}
