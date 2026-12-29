package io.kestra.plugin.core.dashboard.data;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.models.QueryFilter;

import static org.assertj.core.api.Assertions.assertThat;

class DashboardGlobalFiltersTest {
    private final IExecutions executions = new IExecutions() {
    };
    private final ILogs logs = new ILogs() {
    };
    private final IMetrics metrics = new IMetrics() {
    };

    @Test
    void shouldApplySupportedFieldsWhenResourceHasThem() {
        List<QueryFilter> filters = List.of(
            leaf(QueryFilter.Field.NAMESPACE, QueryFilter.Op.EQUALS, "io.kestra"),
            leaf(QueryFilter.Field.STATE, QueryFilter.Op.IN, List.of("FAILED"))
        );

        assertThat(executions.applicableGlobalFilters(filters)).containsExactlyElementsOf(filters);
        assertThat(executions.ignoredGlobalFilterFields(filters)).isEmpty();
    }

    @Test
    void shouldReportUnsupportedFieldAsIgnoredWhenResourceLacksIt() {
        QueryFilter namespace = leaf(QueryFilter.Field.NAMESPACE, QueryFilter.Op.EQUALS, "a");
        List<QueryFilter> filters = List.of(
            namespace,
            leaf(QueryFilter.Field.STATE, QueryFilter.Op.IN, List.of("FAILED")),
            leaf(QueryFilter.Field.STATE, QueryFilter.Op.NOT_IN, List.of("KILLED"))
        );

        assertThat(logs.applicableGlobalFilters(filters)).containsExactly(namespace);
        assertThat(logs.ignoredGlobalFilterFields(filters)).containsExactly(QueryFilter.Field.STATE);
        assertThat(metrics.ignoredGlobalFilterFields(List.of(leaf(QueryFilter.Field.LABELS, QueryFilter.Op.EQUALS, Map.of("team", "data")))))
            .containsExactly(QueryFilter.Field.LABELS);
    }

    @Test
    void shouldIgnoreWholeGroupWhenOneLeafIsUnsupported() {
        List<QueryFilter> filters = List.of(
            node(
                QueryFilter.Logical.OR,
                leaf(QueryFilter.Field.NAMESPACE, QueryFilter.Op.EQUALS, "a"),
                leaf(QueryFilter.Field.STATE, QueryFilter.Op.EQUALS, "FAILED")
            )
        );

        assertThat(logs.applicableGlobalFilters(filters)).isEmpty();
        assertThat(logs.ignoredGlobalFilterFields(filters)).containsExactly(QueryFilter.Field.NAMESPACE, QueryFilter.Field.STATE);
    }

    @Test
    void shouldApplyWholeGroupWhenEveryLeafIsSupported() {
        QueryFilter group = node(
            QueryFilter.Logical.AND,
            leaf(QueryFilter.Field.NAMESPACE, QueryFilter.Op.EQUALS, "a"),
            node(
                QueryFilter.Logical.OR,
                leaf(QueryFilter.Field.STATE, QueryFilter.Op.EQUALS, "FAILED"),
                leaf(QueryFilter.Field.FLOW_ID, QueryFilter.Op.EQUALS, "f")
            )
        );

        assertThat(executions.applicableGlobalFilters(List.of(group))).containsExactly(group);
        assertThat(executions.ignoredGlobalFilterFields(List.of(group))).isEmpty();
    }

    @Test
    void shouldNeitherApplyNorReportTimeFields() {
        QueryFilter namespace = leaf(QueryFilter.Field.NAMESPACE, QueryFilter.Op.EQUALS, "a");
        List<QueryFilter> filters = List.of(
            leaf(QueryFilter.Field.TIME_RANGE, QueryFilter.Op.EQUALS, "PT24H"),
            leaf(QueryFilter.Field.START_DATE, QueryFilter.Op.GREATER_THAN_OR_EQUAL_TO, ZonedDateTime.now()),
            namespace
        );

        assertThat(executions.applicableGlobalFilters(filters)).containsExactly(namespace);
        assertThat(executions.ignoredGlobalFilterFields(filters)).isEmpty();
    }

    @Test
    void shouldSupportOnlyMetricFieldsOnMetricResource() {
        assertThat(QueryFilter.Resource.METRIC.supportedField())
            .containsExactly(QueryFilter.Field.NAMESPACE, QueryFilter.Field.FLOW_ID, QueryFilter.Field.EXECUTION_ID, QueryFilter.Field.TASK_ID);
    }

    private static QueryFilter leaf(QueryFilter.Field field, QueryFilter.Op operation, Object value) {
        return QueryFilter.builder().field(field).operation(operation).value(value).build();
    }

    private static QueryFilter node(QueryFilter.Logical logical, QueryFilter... children) {
        return QueryFilter.builder().logical(logical).children(List.of(children)).build();
    }
}
