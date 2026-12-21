package io.kestra.core.services;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionKind;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.dashboards.charts.Chart;
import io.kestra.core.models.dashboards.charts.DataChart;
import io.kestra.core.models.dashboards.charts.DataChartKPI;
import io.kestra.core.models.flows.State;
import io.kestra.core.repositories.AbstractExecutionRepositoryTest;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.repositories.ArrayListTotal;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.serializers.YamlParser;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.core.dashboard.chart.KPI;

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

        ArrayListTotal<Map<String, Object>> result = chartDataService.generate(tenant, chart, ZonedDateTime.now().minusDays(30), ZonedDateTime.now(), Pageable.UNPAGED);

        assertThat(result).isNotNull();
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

        List<Map<String, Object>> result = chartDataService.generateKPI(tenant, chart, ZonedDateTime.now().minusDays(30), ZonedDateTime.now());

        assertThat(result).isNotEmpty();
    }

    @Test
    @SuppressWarnings({ "rawtypes", "unchecked" })
    void shouldPageWithoutOverlapOrGapWhenAGroupedExecutionChartIsOrdered() throws IOException {
        for (int namespace = 0; namespace < 6; namespace++) {
            for (int flow = 0; flow < 4; flow++) {
                for (State.Type state : List.of(State.Type.SUCCESS, State.Type.FAILED)) {
                    executionRepository.save(AbstractExecutionRepositoryTest.builder(tenant, state, "flow" + flow, "namespace" + namespace).build());
                }
            }
        }
        DataChart chart = (DataChart) YamlParser.parse("""
                             id: timeline_rows
                             type: io.kestra.plugin.core.dashboard.chart.TimeSeries
                             chartOptions:
                               displayName: Timeline rows
                               column: date
                               colorByColumn: state
                             data:
                               type: io.kestra.plugin.core.dashboard.data.Executions
                               columns:
                                 date:
                                   field: START_DATE
                                 state:
                                   field: STATE
                                 namespace:
                                   field: NAMESPACE
                                 flowId:
                                   field: FLOW_ID
                                 total:
                                   agg: COUNT
                               orderBy:
                                 - column: date
                                 - column: namespace
                                 - column: flowId
                                 - column: state
            """, Chart.class);
        ZonedDateTime start = ZonedDateTime.now().minusHours(1);
        ZonedDateTime end = ZonedDateTime.now().plusHours(1);

        ArrayListTotal<Map<String, Object>> all = chartDataService.generate(tenant, chart, start, end, Pageable.UNPAGED);
        List<Map<String, Object>> paged = new ArrayList<>();
        for (int page = 1; page <= 5; page++) {
            paged.addAll(chartDataService.generate(tenant, chart, start, end, Pageable.from(page, 10)));
        }

        assertThat(all.getTotal()).isGreaterThanOrEqualTo(48);
        assertThat(all).isSortedAccordingTo(Comparator
            .comparing((Map<String, Object> row) -> String.valueOf(row.get("date")))
            .thenComparing(row -> String.valueOf(row.get("namespace")))
            .thenComparing(row -> String.valueOf(row.get("flowId"))));
        assertThat(paged).hasSize(all.size()).containsExactlyElementsOf(all);
    }

    @Test
    void shouldCountOnlyTheExecutionsEndedInThePastWindowWhenAnEndDateIsSet() throws IOException {
        // Given
        String namespace = TestsUtils.randomNamespace();
        Instant windowEnd = Instant.now().minus(Duration.ofHours(1));
        ZonedDateTime start = windowEnd.minus(Duration.ofHours(2)).atZone(ZoneOffset.UTC);
        saveExecution(namespace, State.Type.SUCCESS, windowEnd.minus(Duration.ofMinutes(90)), windowEnd.minus(Duration.ofMinutes(60)));
        saveExecution(namespace, State.Type.FAILED, windowEnd.minus(Duration.ofMinutes(90)), windowEnd.plus(Duration.ofMinutes(30)));
        saveExecution(namespace, State.Type.RUNNING, windowEnd.minus(Duration.ofMinutes(30)), null);
        saveExecution(namespace, State.Type.RUNNING, windowEnd.plus(Duration.ofMinutes(30)), null);

        // When
        Map<String, Long> counts = chartDataService.generateStateCounts(tenant, executionsChart(namespace), List.of(), start, windowEnd.atZone(ZoneOffset.UTC), null);

        // Then
        assertThat(counts).containsOnly(Map.entry("SUCCESS", 1L));
    }

    @Test
    void shouldCountEveryExecutionStartedBeforeTheBoundWhenAStartDateFilterHasAnUpperBound() throws IOException {
        // Given
        String namespace = TestsUtils.randomNamespace();
        Instant bound = Instant.now().minus(Duration.ofHours(1));
        ZonedDateTime start = bound.minus(Duration.ofHours(2)).atZone(ZoneOffset.UTC);
        saveExecution(namespace, State.Type.SUCCESS, bound.minus(Duration.ofMinutes(90)), bound.plus(Duration.ofMinutes(30)));
        saveExecution(namespace, State.Type.RUNNING, bound.minus(Duration.ofMinutes(30)), null);
        saveExecution(namespace, State.Type.RUNNING, bound.plus(Duration.ofMinutes(30)), null);
        QueryFilter startedBefore = QueryFilter.builder().field(QueryFilter.Field.START_DATE).operation(QueryFilter.Op.LESS_THAN).value(bound.toString()).build();

        // When
        Map<String, Long> counts = chartDataService.generateStateCounts(tenant, executionsChart(namespace), List.of(startedBefore), start, null, null);

        // Then
        assertThat(counts).containsOnly(Map.entry("SUCCESS", 1L), Map.entry("RUNNING", 1L));
    }

    private void saveExecution(String namespace, State.Type state, Instant startDate, Instant endDate) {
        executionRepository.save(Execution.builder()
            .tenantId(tenant)
            .id(IdUtils.create())
            .namespace(namespace)
            .flowId("flow")
            .flowRevision(1)
            .kind(ExecutionKind.NORMAL)
            .state(new State(state, List.of(
                new State.History(State.Type.CREATED, startDate),
                new State.History(state, endDate == null ? startDate : endDate)
            )))
            .build());
    }

    private static DataChart<?, ?> executionsChart(String namespace) {
        return (DataChart<?, ?>) YamlParser.parse("""
            id: executions_by_state
            type: io.kestra.plugin.core.dashboard.chart.Table
            data:
              type: io.kestra.plugin.core.dashboard.data.Executions
              columns:
                state:
                  field: STATE
              where:
                - field: NAMESPACE
                  type: EQUAL_TO
                  value: %s
            """.formatted(namespace), Chart.class);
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

        ArrayListTotal<Map<String, Object>> result = chartDataService.generate(tenant, chart, ZonedDateTime.now().minusDays(1), null, Pageable.UNPAGED);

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

        ArrayListTotal<Map<String, Object>> result = chartDataService.generate(tenant, chart, ZonedDateTime.now().minusDays(1), null, Pageable.UNPAGED);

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

        ArrayListTotal<Map<String, Object>> result = chartDataService.generate(tenant, chart, ZonedDateTime.now().minusDays(1), null, Pageable.UNPAGED);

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
