package io.kestra.webserver.controllers.api;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.Label;
import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.QueryFilter.Op;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionKind;
import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.models.flows.State;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.repositories.LogDataStoreInterface;
import io.kestra.core.scheduler.model.TriggerState;
import io.kestra.core.scheduler.store.TriggerStateStore;
import io.kestra.core.services.ChartDataService;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.webserver.models.ChartFiltersOverrides;
import io.kestra.webserver.responses.PagedResults;

import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.reactor.http.client.ReactorHttpClient;
import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static io.micronaut.http.HttpRequest.*;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Covers the dashboards bundled with this edition. Storing dashboards of one's own is an Enterprise
 * feature, so its lifecycle is exercised by the Enterprise controller test instead.
 */
@KestraTest
class DashboardControllerTest {

    public static final String DASHBOARD_PATH = "/api/v1/main/dashboards";

    @Inject
    @Client("/")
    ReactorHttpClient client;

    @Inject
    LogDataStoreInterface logRepository;

    @Inject
    ExecutionRepositoryInterface executionRepository;

    @Inject
    TriggerStateStore triggerStateStore;

    @Test
    void shouldPreserveChartColumnOrderWhenExportingEmptyAndNonEmptyCsv() {
        var uuid = IdUtils.create();
        var fakeNamespace = "a-namespace_" + uuid;
        var logTimestamp = Instant.now();
        var fakeExecutionId = "an-execution-id" + uuid;

        String chartYaml = """
            id: table_logs_chart_id
            type: io.kestra.plugin.core.dashboard.chart.Table
            data:
              type: io.kestra.plugin.core.dashboard.data.Logs
              columns:
                chart_execution_id:
                  field: EXECUTION_ID
                chart_namespace:
                  field: NAMESPACE
              where:
                - field: NAMESPACE
                  type: EQUAL_TO
                  value: "%s"
                - field: EXECUTION_ID
                  type: EQUAL_TO
                  value: "%s"
            """.formatted(fakeNamespace, fakeExecutionId);

        var previewRequest = new DashboardController.PreviewRequest(chartYaml, ChartFiltersOverrides.builder().filters(Collections.emptyList()).build());
        byte[] emptyCsvBytes = client.toBlocking().retrieve(POST(DASHBOARD_PATH + "/charts/export", previewRequest), Argument.of(byte[].class));
        var emptyCsv = new String(emptyCsvBytes, StandardCharsets.UTF_8);
        assertThat(emptyCsv).isEqualTo("chart_execution_id,chart_namespace\r\n");

        logRepository.save(
            LogEntry.builder()
                .namespace(fakeNamespace)
                .level(Level.INFO)
                .attemptNumber(1)
                .executionId(fakeExecutionId)
                .tenantId(MAIN_TENANT)
                .executionKind(ExecutionKind.NORMAL)
                .flowId("a-flow-id")
                .timestamp(logTimestamp)
                .message("a message")
                .build()
        );

        PagedResults<Map<String, Object>> chartData = client.toBlocking().retrieve(
            POST(DASHBOARD_PATH + "/charts/preview", previewRequest),
            PagedResults.class
        );
        assertThat(chartData).isNotNull();
        assertThat(chartData.getTotal()).isEqualTo(1);
        assertThat(chartData.getResults().get(0).get("chart_namespace")).isEqualTo(fakeNamespace);
        assertThat(chartData.getResults().get(0).get("chart_execution_id")).isEqualTo(fakeExecutionId);

        // export CSV
        byte[] csvBytes = client.toBlocking().retrieve(POST(DASHBOARD_PATH + "/charts/export", previewRequest), Argument.of(byte[].class));
        var csv = new String(csvBytes, StandardCharsets.UTF_8);
        assertThat(csv).isEqualTo("%s%s,%s\r\n".formatted(emptyCsv, fakeExecutionId, fakeNamespace));
    }

    @Test
    void shouldReportTheDashboardFiltersALogsChartCannotApply() {
        String chartYaml = """
            id: table_logs_chart_id
            type: io.kestra.plugin.core.dashboard.chart.Table
            data:
              type: io.kestra.plugin.core.dashboard.data.Logs
              columns:
                chart_namespace:
                  field: NAMESPACE
            """;
        var previewRequest = new DashboardController.PreviewRequest(
            chartYaml, ChartFiltersOverrides.builder().filters(
                List.of(
                    QueryFilter.builder().field(QueryFilter.Field.NAMESPACE).operation(Op.EQUALS).value("company").build(),
                    QueryFilter.builder().field(QueryFilter.Field.STATE).operation(Op.IN).value(List.of("FAILED")).build()
                )
            ).build()
        );

        DashboardController.ChartData chartData = client.toBlocking().retrieve(
            POST(DASHBOARD_PATH + "/charts/preview", previewRequest),
            DashboardController.ChartData.class
        );

        assertThat(chartData.ignoredFilters()).containsExactly(QueryFilter.Field.STATE);
    }

    @Test
    void shouldCountExecutionsByStateWhenPreviewingChart() {
        String namespace = saveExecutionsByState(State.Type.SUCCESS, State.Type.SUCCESS, State.Type.FAILED);
        var namespaceFilter = QueryFilter.builder().field(QueryFilter.Field.NAMESPACE).operation(Op.EQUALS).value(namespace).build();
        var failedFilter = QueryFilter.builder().field(QueryFilter.Field.STATE).operation(Op.IN).value(List.of("FAILED")).build();

        DashboardController.ChartStateCounts counts = previewStateCounts(EXECUTIONS_CHART_YAML, List.of(namespaceFilter));
        assertThat(counts.counts()).containsOnly(Map.entry("SUCCESS", 2L), Map.entry("FAILED", 1L));

        DashboardController.ChartStateCounts failedOnly = previewStateCounts(EXECUTIONS_CHART_YAML, List.of(namespaceFilter, failedFilter));
        assertThat(failedOnly.counts()).containsOnly(Map.entry("FAILED", 1L));
    }

    @Test
    void shouldCountOnlyTheStatesTheChartWhereAllowsWhenPreviewingChart() {
        String namespace = saveExecutionsByState(State.Type.SUCCESS, State.Type.SUCCESS, State.Type.FAILED);
        var namespaceFilter = QueryFilter.builder().field(QueryFilter.Field.NAMESPACE).operation(Op.EQUALS).value(namespace).build();

        String chartYaml = """
            id: table_executions_chart_id
            type: io.kestra.plugin.core.dashboard.chart.Table
            data:
              type: io.kestra.plugin.core.dashboard.data.Executions
              columns:
                execution_state:
                  field: STATE
              where:
                - field: STATE
                  type: IN
                  values:
                    - FAILED
            """;

        // the chart's own where must narrow the counts exactly as it narrows the table rows
        DashboardController.ChartStateCounts counts = previewStateCounts(chartYaml, List.of(namespaceFilter));
        assertThat(counts.counts()).containsOnly(Map.entry("FAILED", 1L));

        PagedResults<?> rows = client.toBlocking().retrieve(
            POST(DASHBOARD_PATH + "/charts/preview", new DashboardController.PreviewRequest(chartYaml, ChartFiltersOverrides.builder().filters(List.of(namespaceFilter)).build())),
            PagedResults.class
        );
        assertThat(rows.getTotal()).isEqualTo(counts.counts().values().stream().mapToLong(Long::longValue).sum());
    }

    @Test
    void shouldCountNothingWhenPreviewingChartWithoutMatchingExecutions() {
        var namespaceFilter = QueryFilter.builder().field(QueryFilter.Field.NAMESPACE).operation(Op.EQUALS).value(TestsUtils.randomNamespace()).build();

        assertThat(previewStateCounts(EXECUTIONS_CHART_YAML, List.of(namespaceFilter)).counts()).isEmpty();
    }

    @Test
    void shouldTreatMissingGlobalFilterAsNoFilterWhenCountingExecutionsByState() {
        DashboardController.ChartStateCounts counts = client.toBlocking().retrieve(
            POST(DASHBOARD_PATH + "/charts/state-counts", new DashboardController.PreviewRequest(EXECUTIONS_CHART_YAML, null)),
            DashboardController.ChartStateCounts.class
        );

        assertThat(counts.counts()).isNotNull();
    }

    @Test
    void shouldRejectStateCountsWhenChartIsOnLogsData() {
        String chartYaml = """
            id: table_logs_chart_id
            type: io.kestra.plugin.core.dashboard.chart.Table
            data:
              type: io.kestra.plugin.core.dashboard.data.Logs
              columns:
                chart_message:
                  field: MESSAGE
            """;

        HttpClientResponseException exception = Assertions.assertThrows(
            HttpClientResponseException.class,
            () -> previewStateCounts(chartYaml, List.of())
        );

        assertThat(exception.getStatus().getCode()).isEqualTo(422);
        assertThat(exception.getMessage()).contains("Only a chart on Executions data can be counted by state");
    }

    @Test
    void shouldRejectStateCountsWhenChartIsNotADataChart() {
        String chartYaml = """
            id: a_markdown_chart_id
            type: io.kestra.plugin.core.dashboard.chart.Markdown
            source:
              type: Text
              content: hello
            """;

        HttpClientResponseException exception = Assertions.assertThrows(
            HttpClientResponseException.class,
            () -> previewStateCounts(chartYaml, List.of())
        );

        assertThat(exception.getStatus().getCode()).isEqualTo(422);
        assertThat(exception.getMessage()).contains("Only data charts can be counted by state");
    }

    @Test
    void shouldKeepTheWindowStartWhenAStartDateFilterHasAnUpperBound() {
        // Given
        String namespace = TestsUtils.randomNamespace();
        Instant bound = Instant.now().minus(Duration.ofHours(1));
        saveExecution(namespace, State.Type.SUCCESS, bound.minus(Duration.ofMinutes(90)), bound.plus(Duration.ofMinutes(30)));
        saveExecution(namespace, State.Type.RUNNING, bound.minus(Duration.ofMinutes(30)), null);
        saveExecution(namespace, State.Type.RUNNING, bound.plus(Duration.ofMinutes(30)), null);
        List<QueryFilter> filters = List.of(
            QueryFilter.builder().field(QueryFilter.Field.NAMESPACE).operation(Op.EQUALS).value(namespace).build(),
            QueryFilter.builder().field(QueryFilter.Field.START_DATE).operation(Op.GREATER_THAN_OR_EQUAL_TO).value(bound.minus(Duration.ofHours(2)).toString()).build(),
            QueryFilter.builder().field(QueryFilter.Field.START_DATE).operation(Op.LESS_THAN).value(bound.toString()).build()
        );

        // When
        DashboardController.ChartStateCounts counts = previewStateCounts(EXECUTIONS_CHART_YAML, filters);

        // Then
        assertThat(counts.counts()).containsOnly(Map.entry("SUCCESS", 1L), Map.entry("RUNNING", 1L));
    }

    @Test
    void shouldGroupAPastChunkByHourWhenAStartDateFilterClosesIt() {
        // Given
        String namespace = TestsUtils.randomNamespace();
        ZonedDateTime chunkStart = ZonedDateTime.now().minusDays(2).truncatedTo(ChronoUnit.DAYS);
        ZonedDateTime noon = chunkStart.plusHours(12);
        saveExecution(namespace, State.Type.SUCCESS, noon.minusMinutes(5).toInstant(), noon.minusMinutes(4).toInstant());
        saveExecution(namespace, State.Type.SUCCESS, noon.plusMinutes(5).toInstant(), noon.plusMinutes(6).toInstant());
        String chartYaml = """
            id: executions_density
            type: io.kestra.plugin.core.dashboard.chart.TimeSeries
            chartOptions:
              displayName: Executions density
              column: date
            data:
              type: io.kestra.plugin.core.dashboard.data.Executions
              columns:
                date:
                  field: START_DATE
                total:
                  agg: COUNT
            """;
        List<QueryFilter> filters = List.of(
            QueryFilter.builder().field(QueryFilter.Field.NAMESPACE).operation(Op.EQUALS).value(namespace).build(),
            QueryFilter.builder().field(QueryFilter.Field.START_DATE).operation(Op.GREATER_THAN_OR_EQUAL_TO).value(chunkStart.toInstant().toString()).build(),
            QueryFilter.builder().field(QueryFilter.Field.START_DATE).operation(Op.LESS_THAN).value(chunkStart.plusDays(1).toInstant().toString()).build()
        );

        // When
        DashboardController.ChartData chartData = client.toBlocking().retrieve(
            POST(DASHBOARD_PATH + "/charts/preview", new DashboardController.PreviewRequest(chartYaml, ChartFiltersOverrides.builder().filters(filters).build())),
            DashboardController.ChartData.class
        );

        // Then
        assertThat(chartData.results()).hasSize(2).allSatisfy(row -> assertThat(((Number) row.get("total")).longValue()).isEqualTo(1L));
    }

    private void saveExecution(String namespace, State.Type state, Instant startDate, Instant endDate) {
        executionRepository.save(
            Execution.builder()
                .tenantId(MAIN_TENANT)
                .id(IdUtils.create())
                .namespace(namespace)
                .flowId("flow")
                .state(new State(state, List.of(
                    new State.History(State.Type.CREATED, startDate),
                    new State.History(state, endDate == null ? startDate : endDate)
                )))
                .build()
        );
    }

    private static final String EXECUTIONS_CHART_YAML = """
        id: table_executions_chart_id
        type: io.kestra.plugin.core.dashboard.chart.Table
        data:
          type: io.kestra.plugin.core.dashboard.data.Executions
          columns:
            execution_state:
              field: STATE
        """;

    private String saveExecutionsByState(State.Type... states) {
        String namespace = TestsUtils.randomNamespace();
        for (State.Type state : states) {
            executionRepository.save(
                Execution.builder()
                    .tenantId(MAIN_TENANT)
                    .id(IdUtils.create())
                    .namespace(namespace)
                    .flowId("flow")
                    .state(new State(state))
                    .build()
            );
        }
        return namespace;
    }

    private DashboardController.ChartStateCounts previewStateCounts(String chartYaml, List<QueryFilter> filters) {
        return client.toBlocking().retrieve(
            POST(DASHBOARD_PATH + "/charts/state-counts", new DashboardController.PreviewRequest(chartYaml, ChartFiltersOverrides.builder().filters(filters).build())),
            DashboardController.ChartStateCounts.class
        );
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldLinkExecutionsInChartDataButNotInTheExport() {
        String namespace = saveExecutionsByState(State.Type.SUCCESS);
        String chartYaml = """
            id: executions_without_flow
            type: io.kestra.plugin.core.dashboard.chart.Table
            data:
              type: io.kestra.plugin.core.dashboard.data.Executions
              columns:
                id:
                  field: ID
              where:
                - field: NAMESPACE
                  type: EQUAL_TO
                  value: "%s"
            """.formatted(namespace);
        var previewRequest = new DashboardController.PreviewRequest(chartYaml, ChartFiltersOverrides.builder().filters(Collections.emptyList()).build());

        PagedResults<Map<String, Object>> chartData = client.toBlocking().retrieve(POST(DASHBOARD_PATH + "/charts/preview", previewRequest), PagedResults.class);
        assertThat(chartData.getResults()).singleElement()
            .extracting(row -> row.get(ChartDataService.EXECUTION_LINK_KEY))
            .isEqualTo(Map.of("namespace", namespace, "flowId", "flow"));

        byte[] ion = client.toBlocking().retrieve(POST(DASHBOARD_PATH + "/charts/export?format=ION", previewRequest), Argument.of(byte[].class));
        assertThat(new String(ion, StandardCharsets.UTF_8))
            .contains(String.valueOf(chartData.getResults().getFirst().get("id")))
            .doesNotContain(ChartDataService.EXECUTION_LINK_KEY);
    }

    @Test
    void shouldExportChartFromDefaultDashboardSentinel() {
        // the "_default" id is a reserved sentinel resolving to the built-in default dashboard, not a stored one
        DashboardController.DashboardResponse defaultDashboard = client.toBlocking().retrieve(
            GET(DASHBOARD_PATH + "/_default"),
            DashboardController.DashboardResponse.class
        );
        assertThat(defaultDashboard).isNotNull();
        assertThat(defaultDashboard.getId()).isEqualTo("_default");
        assertThat(defaultDashboard.getCharts()).hasSize(9);

        byte[] csvBytes = client.toBlocking().retrieve(
            POST(DASHBOARD_PATH + "/_default/charts/logs_timeseries/export", ChartFiltersOverrides.builder().filters(Collections.emptyList()).build()),
            Argument.of(byte[].class)
        );
        var csv = new String(csvBytes, StandardCharsets.UTF_8);
        assertThat(csv).contains("date").contains("level").contains("total");
    }

    @Test
    void shouldServeEveryChartOfDefaultDashboardAfterValidation() {
        DashboardController.DashboardResponse defaultDashboard = client.toBlocking().retrieve(
            GET(DASHBOARD_PATH + "/_default"),
            DashboardController.DashboardResponse.class
        );

        for (var chart : defaultDashboard.getCharts()) {
            var response = client.toBlocking().exchange(
                POST(DASHBOARD_PATH + "/_default/charts/" + chart.getId() + "/export", ChartFiltersOverrides.builder().filters(Collections.emptyList()).build())
            );
            assertThat(response.getStatus().getCode()).as(chart.getId()).isEqualTo(200);
        }
    }

    @Test
    void shouldTreatNullFiltersAsNoFiltersOnChartData() {
        // Raw JSON body with an explicit "filters":null, matching the reported repro exactly -
        // going through ChartFiltersOverrides' builder would drop the null key (NON_NULL inclusion)
        // and never exercise the bug. Export is the only route reaching the dashboard query builder
        // in this edition, charts being rendered from their definition instead.
        HttpResponse<byte[]> exported = client.toBlocking().exchange(
            POST(DASHBOARD_PATH + "/_default/charts/total_executions_timeseries/export", "{\"filters\":null}").contentType(MediaType.APPLICATION_JSON),
            Argument.of(byte[].class)
        );
        assertThat(exported.getStatus().getCode()).isEqualTo(200);
    }

    @Test
    void shouldReturnBuiltinDefaultDashboardDefinitions() {
        Map definitions = client.toBlocking().retrieve(
            GET(DASHBOARD_PATH + "/defaults/definitions"),
            Map.class
        );
        assertThat(definitions).containsOnlyKeys("main", "flow", "namespace");
        assertThat((String) definitions.get("main")).contains("kpi_success_ratio");
        assertThat((String) definitions.get("flow")).contains("--NAMESPACE--").contains("--FLOW--");
        assertThat((String) definitions.get("namespace")).contains("kpi_success_ratio");
    }

    @Test
    void shouldPreviewChartFilteredByLabels() {
        String namespace = TestsUtils.randomNamespace();
        executionRepository.save(
            Execution.builder()
                .tenantId(MAIN_TENANT)
                .id(IdUtils.create())
                .namespace(namespace)
                .flowId("flow")
                .state(new State())
                .labels(Label.from(Map.of("a", "b")))
                .build()
        );
        String idForLabelAC = IdUtils.create();
        executionRepository.save(
            Execution.builder()
                .tenantId(MAIN_TENANT)
                .id(idForLabelAC)
                .namespace(namespace)
                .flowId("flow")
                .state(new State())
                .labels(Label.from(Map.of("a", "c")))
                .build()
        );

        String chartYaml = """
            id: table_executions_chart_id
            type: io.kestra.plugin.core.dashboard.chart.Table
            data:
              type: io.kestra.plugin.core.dashboard.data.Executions
              columns:
                execution_id:
                  field: ID
              where:
                - field: NAMESPACE
                  type: EQUAL_TO
                  value: "%s"
            """.formatted(namespace);

        // Compute a dashboard, making sure the query is correct
        var previewRequest = new DashboardController.PreviewRequest(
            chartYaml, ChartFiltersOverrides.builder().filters(
                List.of(
                    QueryFilter.builder()
                        .field(QueryFilter.Field.LABELS)
                        .operation(QueryFilter.Op.EQUALS)
                        .value("a:c")
                        .build()
                )
            ).build()
        );

        PagedResults<Map<String, Object>> chartData = client.toBlocking().retrieve(
            POST(DASHBOARD_PATH + "/charts/preview", previewRequest),
            PagedResults.class
        );
        assertThat(chartData).isNotNull();
        assertThat(chartData.getTotal()).isEqualTo(1);
        assertThat(chartData.getResults().get(0).get("execution_id")).isEqualTo(idForLabelAC);
    }

    @Test
    void shouldExcludeDisabledTriggersFromNextExecutionsChart() {
        String namespace = TestsUtils.randomNamespace();

        String enabledTriggerId = IdUtils.create();
        triggerStateStore.save(
            TriggerState.builder()
                .tenantId(MAIN_TENANT)
                .namespace(namespace)
                .flowId("flow")
                .triggerId(enabledTriggerId)
                .workerId("worker")
                .nextEvaluationDate(Instant.now())
                .disabled(false)
                .build()
        );

        String disabledTriggerId = IdUtils.create();
        triggerStateStore.save(
            TriggerState.builder()
                .tenantId(MAIN_TENANT)
                .namespace(namespace)
                .flowId("flow")
                .triggerId(disabledTriggerId)
                .workerId("worker")
                .nextEvaluationDate(Instant.now())
                .disabled(true)
                .build()
        );

        String chartYaml = """
            id: table_next_executions_chart_id
            type: io.kestra.plugin.core.dashboard.chart.Table
            data:
              type: io.kestra.plugin.core.dashboard.data.Triggers
              columns:
                trigger_id:
                  field: TRIGGER_ID
              where:
                - field: NAMESPACE
                  type: EQUAL_TO
                  value: "%s"
                - field: DISABLED
                  type: EQUAL_TO
                  value: false
            """.formatted(namespace);

        var previewRequest = new DashboardController.PreviewRequest(chartYaml, null);

        PagedResults<Map<String, Object>> chartData = client.toBlocking().retrieve(
            POST(DASHBOARD_PATH + "/charts/preview", previewRequest),
            PagedResults.class
        );

        assertThat(chartData).isNotNull();
        assertThat(chartData.getTotal()).isEqualTo(1);
        assertThat(chartData.getResults().get(0).get("trigger_id")).isEqualTo(enabledTriggerId);
    }

    @Test
    void shouldSortRecentExecutionsOfDefaultDashboardByMostRecentStartDate() {
        String namespace = TestsUtils.randomNamespace();
        Instant now = Instant.now();
        // saved out of order on purpose, so a result sorted by insertion cannot pass
        for (var flowAndAge : List.of(Map.entry("middle", 2L), Map.entry("newest", 1L), Map.entry("oldest", 3L))) {
            Instant startDate = now.minus(Duration.ofHours(flowAndAge.getValue()));
            executionRepository.save(
                Execution.builder()
                    .tenantId(MAIN_TENANT)
                    .id(IdUtils.create())
                    .namespace(namespace)
                    .flowId(flowAndAge.getKey())
                    .state(State.of(State.Type.SUCCESS, List.of(new State.History(State.Type.CREATED, startDate), new State.History(State.Type.SUCCESS, startDate.plusSeconds(1)))))
                    .build()
            );
        }

        String csv = exportDefaultChart("recent_executions", namespace);

        assertThat(csv.indexOf("newest")).isPositive().isLessThan(csv.indexOf("middle"));
        assertThat(csv.indexOf("middle")).isLessThan(csv.indexOf("oldest"));
    }

    /**
     * The Upcoming tab of the Executions table has no stored chart: the frontend builds this Triggers
     * table and sends its YAML through the content-based routes, so the ordering it relies on is
     * covered here rather than against a dashboard definition.
     */
    @Test
    void shouldSortUpcomingTriggersBySoonestFirst() {
        String namespace = TestsUtils.randomNamespace();
        Instant now = Instant.now();
        // saved out of order on purpose, so a result sorted by insertion cannot pass
        for (var flowAndOffset : List.of(Map.entry("middle", 2L), Map.entry("last", 3L), Map.entry("soonest", 1L))) {
            triggerStateStore.save(
                TriggerState.builder()
                    .tenantId(MAIN_TENANT)
                    .namespace(namespace)
                    .flowId(flowAndOffset.getKey())
                    .triggerId(IdUtils.create())
                    .workerId("worker")
                    .nextEvaluationDate(now.plus(Duration.ofHours(flowAndOffset.getValue())))
                    .disabled(false)
                    .build()
            );
        }
        triggerStateStore.save(
            TriggerState.builder()
                .tenantId(MAIN_TENANT)
                .namespace(namespace)
                .flowId("disabled")
                .triggerId(IdUtils.create())
                .workerId("worker")
                .nextEvaluationDate(now)
                .disabled(true)
                .build()
        );

        String csv = exportUpcomingChart(namespace);

        assertThat(csv).doesNotContain("disabled");
        assertThat(csv.indexOf("soonest")).isPositive().isLessThan(csv.indexOf("middle"));
        assertThat(csv.indexOf("middle")).isLessThan(csv.indexOf("last"));
    }

    private String exportUpcomingChart(String namespace) {
        String chartYaml = """
            id: recent_executions__upcoming
            type: io.kestra.plugin.core.dashboard.chart.Table
            chartOptions:
              displayName: Executions
              pagination:
                enabled: true
            data:
              type: io.kestra.plugin.core.dashboard.data.Triggers
              columns:
                namespace:
                  field: NAMESPACE
                flowId:
                  field: FLOW_ID
                triggerId:
                  field: TRIGGER_ID
                next_execution_date:
                  field: NEXT_EXECUTION_DATE
              where:
                - field: DISABLED
                  type: EQUAL_TO
                  value: false
              orderBy:
                - column: next_execution_date
                  order: ASC
            """;
        var globalFilter = ChartFiltersOverrides.builder().filters(
            List.of(QueryFilter.builder().field(QueryFilter.Field.NAMESPACE).operation(Op.EQUALS).value(namespace).build())
        ).build();
        byte[] csv = client.toBlocking().retrieve(
            POST(DASHBOARD_PATH + "/charts/export", new DashboardController.PreviewRequest(chartYaml, globalFilter)),
            Argument.of(byte[].class)
        );
        return new String(csv, StandardCharsets.UTF_8);
    }

    private String exportDefaultChart(String chartId, String namespace) {
        var filters = ChartFiltersOverrides.builder().filters(
            List.of(QueryFilter.builder().field(QueryFilter.Field.NAMESPACE).operation(Op.EQUALS).value(namespace).build())
        ).build();
        byte[] csv = client.toBlocking().retrieve(
            POST(DASHBOARD_PATH + "/_default/charts/" + chartId + "/export", filters),
            Argument.of(byte[].class)
        );
        return new String(csv, StandardCharsets.UTF_8);
    }

    @Test
    void previewShouldRejectCatastrophicRegexInWhereClause() {
        // A REGEX filter embedded directly in an ad-hoc (non-persisted) chart definition must be
        // rejected before it ever reaches a repository backend — this endpoint bypasses the normal
        // dashboard create/update validation, so the chart itself must still be validated.
        String chartYaml = """
            id: table_executions_chart_id
            type: io.kestra.plugin.core.dashboard.chart.Table
            data:
              type: io.kestra.plugin.core.dashboard.data.Executions
              columns:
                execution_id:
                  field: ID
              where:
                - field: NAMESPACE
                  type: REGEX
                  value: "(a+)+"
            """;

        var previewRequest = new DashboardController.PreviewRequest(chartYaml, null);

        HttpClientResponseException httpClientResponseException = Assertions.assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                POST(DASHBOARD_PATH + "/charts/preview", previewRequest),
                PagedResults.class
            )
        );
        assertThat(httpClientResponseException.getStatus().getCode()).isEqualTo(422);
        assertThat(httpClientResponseException.getMessage()).contains("catastrophic backtracking");
    }

    @Test
    void shouldRejectCatastrophicRegexInGlobalFilters() {
        var catastrophic = ChartFiltersOverrides.builder().filters(
            List.of(
                QueryFilter.builder()
                    .field(QueryFilter.Field.NAMESPACE)
                    .operation(QueryFilter.Op.REGEX)
                    .value("(a+)+$")
                    .build()
            )
        ).build();
        String chartYaml = """
            id: table_executions_chart_id
            type: io.kestra.plugin.core.dashboard.chart.Table
            data:
              type: io.kestra.plugin.core.dashboard.data.Executions
              columns:
                execution_id:
                  field: ID
            """;

        HttpClientResponseException preview = Assertions.assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                POST(DASHBOARD_PATH + "/charts/preview", new DashboardController.PreviewRequest(chartYaml, catastrophic)),
                PagedResults.class
            )
        );
        HttpClientResponseException export = Assertions.assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                POST(DASHBOARD_PATH + "/_default/charts/logs_timeseries/export", catastrophic),
                Argument.of(byte[].class)
            )
        );

        assertThat(preview.getStatus().getCode()).isEqualTo(400);
        assertThat(preview.getMessage()).contains("catastrophic backtracking");
        assertThat(export.getStatus().getCode()).isEqualTo(400);
    }

    @Test
    void shouldReturnValidationErrorWhenWhereFilterHasNoField() {
        String chartYaml = """
            id: table_executions_chart_id
            type: io.kestra.plugin.core.dashboard.chart.Table
            data:
              type: io.kestra.plugin.core.dashboard.data.Executions
              columns:
                execution_id:
                  field: ID
              where:
                - labelKey: area
                  type: EQUAL_TO
                  value: frontend
            """;

        var previewRequest = new DashboardController.PreviewRequest(chartYaml, null);

        HttpClientResponseException httpClientResponseException = Assertions.assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                POST(DASHBOARD_PATH + "/charts/preview", previewRequest),
                PagedResults.class
            )
        );
        assertThat(httpClientResponseException.getStatus().getCode()).isEqualTo(422);
        assertThat(httpClientResponseException.getResponse().getBody(String.class).orElseThrow()).contains("data.where[0].field: must not be null");
    }

    @Test
    void shouldReturnValidationErrorWhenKpiNumeratorFilterHasNoField() {
        String chartYaml = """
            id: kpi_chart_id
            type: io.kestra.plugin.core.dashboard.chart.KPI
            chartOptions:
              displayName: KPI
              numberType: PERCENTAGE
            data:
              type: io.kestra.plugin.core.dashboard.data.ExecutionsKPI
              columns:
                field: ID
                agg: COUNT
              numerator:
                - labelKey: area
                  type: EQUAL_TO
                  value: frontend
            """;

        var previewRequest = new DashboardController.PreviewRequest(chartYaml, null);

        HttpClientResponseException httpClientResponseException = Assertions.assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                POST(DASHBOARD_PATH + "/charts/preview", previewRequest),
                PagedResults.class
            )
        );
        assertThat(httpClientResponseException.getStatus().getCode()).isEqualTo(422);
        assertThat(httpClientResponseException.getResponse().getBody(String.class).orElseThrow()).contains("`data.numerator[0].field` is required.");
    }

    @Test
    void shouldProcessDashboardIntervalRangeGreaterThanYear() {
        String namespace = TestsUtils.randomNamespace();
        executionRepository.save(
            Execution.builder()
                .tenantId(MAIN_TENANT)
                .id(IdUtils.create())
                .namespace(namespace)
                .flowId("flow")
                .state(new State(State.Type.SUCCESS))
                .build()
        );

        String chartYaml = """
            id: total_executions_timeseries
            type: io.kestra.plugin.core.dashboard.chart.TimeSeries
            chartOptions:
              description: Executions duration and count per date
              displayName: Total Executions
              legend:
                enabled: true
              column: date
              colorByColumn: state
              width: 8
            data:
              type: io.kestra.plugin.core.dashboard.data.Executions
              columns:
                date:
                  field: START_DATE
                  displayName: Date
                state:
                  field: STATE
                total:
                  displayName: Executions
                  agg: COUNT
                  graphStyle: BARS
                duration:
                  field: DURATION
                  displayName: Duration
                  agg: SUM
                  graphStyle: LINES
            """;

        ZonedDateTime currentTime = ZonedDateTime.now();

        List<QueryFilter> filters = List.of(
            QueryFilter.builder().field(QueryFilter.Field.START_DATE).value(currentTime.minusDays(2)).operation(Op.GREATER_THAN_OR_EQUAL_TO).build(),
            QueryFilter.builder().field(QueryFilter.Field.END_DATE).value(currentTime.plusYears(2)).operation(Op.LESS_THAN_OR_EQUAL_TO).build()
        );

        var globalChartOptions = ChartFiltersOverrides.builder().filters(filters).build();

        var previewRequest = new DashboardController.PreviewRequest(chartYaml, globalChartOptions);

        var chartData = client.toBlocking().retrieve(
            POST(DASHBOARD_PATH + "/charts/preview", previewRequest),
            PagedResults.class
        );

        assertThat(chartData).isNotNull();
        assertThat(chartData.getTotal()).isGreaterThan(0L);
        assertThat(chartData.getResults()).isNotNull().isNotEmpty();
    }

    @Test
    void shouldReturnAnEmptyPageWhenSearchingDashboards() {
        PagedResults<?> results = client.toBlocking().retrieve(
            GET(DASHBOARD_PATH),
            PagedResults.class
        );

        assertThat(results.getTotal()).isZero();
        assertThat(results.getResults()).isEmpty();
    }

    @Test
    void shouldNotFindADashboardOtherThanTheBuiltInDefault() {
        HttpClientResponseException exception = Assertions.assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(GET(DASHBOARD_PATH + "/" + IdUtils.create()))
        );

        assertThat(exception.getStatus().getCode()).isEqualTo(404);
    }

    @Test
    void shouldNotExposeDashboardCreation() {
        String dashboardYaml = """
            id: a-dashboard
            title: A dashboard
            charts:
              - id: a_chart
                type: io.kestra.plugin.core.dashboard.chart.Markdown
                chartOptions:
                  displayName: A chart
                source:
                  type: io.kestra.plugin.core.dashboard.chart.mardown.sources.Text
                  content: hello
            """;

        HttpClientResponseException exception = Assertions.assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(POST(DASHBOARD_PATH, dashboardYaml).contentType(MediaType.APPLICATION_YAML))
        );

        assertThat(exception.getStatus().getCode()).isIn(404, 405);
    }
}
