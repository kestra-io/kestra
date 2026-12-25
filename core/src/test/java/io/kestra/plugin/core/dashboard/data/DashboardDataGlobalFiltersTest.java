package io.kestra.plugin.core.dashboard.data;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.dashboards.filters.Contains;
import io.kestra.core.models.dashboards.filters.EqualTo;
import io.kestra.core.models.dashboards.filters.In;
import io.kestra.core.models.dashboards.filters.IsNotNull;
import io.kestra.core.models.dashboards.filters.IsNull;
import io.kestra.core.models.dashboards.filters.NotContains;
import io.kestra.core.models.dashboards.filters.NotIn;
import io.kestra.core.models.dashboards.filters.Or;
import io.kestra.core.models.executions.ExecutionKind;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DashboardDataGlobalFiltersTest {
    @Test
    void shouldMapLabelFiltersForExecutions() {
        // Given
        Map<String, String> labelsInFilter = new LinkedHashMap<>();
        labelsInFilter.put("environment", "prod");
        labelsInFilter.put("team", "data");

        List<QueryFilter> filters = List.of(
            QueryFilter.builder()
                .field(QueryFilter.Field.LABELS)
                .operation(QueryFilter.Op.EQUALS)
                .value(Map.of("environment", "prod"))
                .build(),
            QueryFilter.builder()
                .field(QueryFilter.Field.LABELS)
                .operation(QueryFilter.Op.IN)
                .value(labelsInFilter)
                .build(),
            QueryFilter.builder()
                .field(QueryFilter.Field.LABELS)
                .operation(QueryFilter.Op.NOT_IN)
                .value(Map.of("team", List.of("platform", "data")))
                .build(),
            QueryFilter.builder()
                .field(QueryFilter.Field.LABELS)
                .operation(QueryFilter.Op.CONTAINS)
                .value(Map.of("region", "eu"))
                .build(),
            QueryFilter.builder()
                .field(QueryFilter.Field.LABELS)
                .operation(QueryFilter.Op.NOT_CONTAINS)
                .value(Map.of("region", "us"))
                .build(),
            QueryFilter.builder()
                .field(QueryFilter.Field.LABELS)
                .operation(QueryFilter.Op.IS_NULL)
                .value(Map.of("deprecated", ""))
                .build(),
            QueryFilter.builder()
                .field(QueryFilter.Field.LABELS)
                .operation(QueryFilter.Op.IS_NOT_NULL)
                .value("owner")
                .build()
        );

        IExecutions iExecutions = new IExecutions() {
        };

        // When
        var where = iExecutions.whereWithGlobalFilters(filters, null, null, null);

        // Then
        assertThat(where).hasSize(7);

        EqualTo<?> equalTo = (EqualTo<?>) where.get(0);
        assertThat(((Enum<?>) equalTo.getField()).name()).isEqualTo(IExecutions.Fields.LABELS.name());
        assertThat(equalTo.getKey()).isEqualTo("environment");
        assertThat(equalTo.getValue()).isEqualTo("prod");

        Or<?> inOr = (Or<?>) where.get(1);
        assertThat(inOr.getValues()).hasSize(2);
        In<?> firstIn = (In<?>) inOr.getValues().get(0);
        assertThat(firstIn.getKey()).isEqualTo("environment");
        assertThat(firstIn.getValues()).containsExactly("prod");
        In<?> secondIn = (In<?>) inOr.getValues().get(1);
        assertThat(secondIn.getKey()).isEqualTo("team");
        assertThat(secondIn.getValues()).containsExactly("data");

        NotIn<?> notIn = (NotIn<?>) where.get(2);
        assertThat(notIn.getKey()).isEqualTo("team");
        assertThat(notIn.getValues()).containsExactly("platform", "data");

        Contains<?> contains = (Contains<?>) where.get(3);
        assertThat(contains.getKey()).isEqualTo("region");
        assertThat(contains.getValue()).isEqualTo("eu");

        NotContains<?> notContains = (NotContains<?>) where.get(4);
        assertThat(notContains.getKey()).isEqualTo("region");
        assertThat(notContains.getValue()).isEqualTo("us");

        IsNull<?> isNull = (IsNull<?>) where.get(5);
        assertThat(isNull.getKey()).isEqualTo("deprecated");

        IsNotNull<?> isNotNull = (IsNotNull<?>) where.get(6);
        assertThat(isNotNull.getKey()).isEqualTo("owner");
    }

    @Test
    void shouldKeepChartFilterWhenGlobalFilterTargetsTheSameField() {
        EqualTo<IExecutions.Fields> chartFilter = EqualTo.<IExecutions.Fields> builder()
            .field(IExecutions.Fields.NAMESPACE)
            .value("company.a")
            .build();
        QueryFilter globalFilter = QueryFilter.builder()
            .field(QueryFilter.Field.NAMESPACE)
            .operation(QueryFilter.Op.EQUALS)
            .value("company.b")
            .build();

        IExecutions iExecutions = new IExecutions() {
        };

        var where = iExecutions.whereWithGlobalFilters(List.of(globalFilter), null, null, List.of(chartFilter));

        assertThat(where).hasSize(2);
        assertThat(where.get(0)).isSameAs(chartFilter);
        assertThat(where.get(1)).isInstanceOf(EqualTo.class);
        assertThat(((EqualTo<?>) where.get(1)).getValue()).isEqualTo("company.b");
    }

    @Test
    void shouldReportOnlyTheGlobalFiltersTheDataSourceCannotApply() {
        List<QueryFilter> filters = List.of(
            QueryFilter.builder().field(QueryFilter.Field.NAMESPACE).operation(QueryFilter.Op.EQUALS).value("company").build(),
            QueryFilter.builder().field(QueryFilter.Field.STATE).operation(QueryFilter.Op.IN).value(List.of("FAILED")).build(),
            QueryFilter.builder().field(QueryFilter.Field.LABELS).operation(QueryFilter.Op.EQUALS).value(Map.of("team", "data")).build(),
            QueryFilter.builder().field(QueryFilter.Field.STATE).operation(QueryFilter.Op.NOT_IN).value(List.of("KILLED")).build(),
            QueryFilter.builder().field(QueryFilter.Field.SCOPE).operation(QueryFilter.Op.EQUALS).value("USER").build(),
            QueryFilter.builder().field(QueryFilter.Field.TIME_RANGE).operation(QueryFilter.Op.EQUALS).value("PT24H").build()
        );

        ILogs iLogs = new ILogs() {
        };
        IExecutions iExecutions = new IExecutions() {
        };

        assertThat(iLogs.ignoredGlobalFilterFields(filters))
            .containsExactly(QueryFilter.Field.STATE, QueryFilter.Field.LABELS, QueryFilter.Field.SCOPE);
        assertThat(iExecutions.ignoredGlobalFilterFields(filters)).isEmpty();
    }

    @Test
    void shouldLeaveOutAndReportAKindGroupForLogs() {
        QueryFilter namespace = leaf(QueryFilter.Field.NAMESPACE, QueryFilter.Op.EQUALS, "company.team");
        QueryFilter kindIsNullOrNormal = group(QueryFilter.Logical.OR, leaf(QueryFilter.Field.KIND, QueryFilter.Op.IS_NULL, null), leaf(QueryFilter.Field.KIND, QueryFilter.Op.EQUALS, ExecutionKind.NORMAL));

        ILogs iLogs = new ILogs() {
        };

        assertThat(iLogs.whereWithGlobalFilters(List.of(namespace, kindIsNullOrNormal), null, null, null))
            .singleElement().extracting("field").isEqualTo(ILogs.Fields.NAMESPACE);
        assertThat(iLogs.ignoredGlobalFilterFields(List.of(namespace, kindIsNullOrNormal))).containsExactly(QueryFilter.Field.KIND);
    }

    @Test
    void shouldMapNestedGroupsForExecutionsAndReportTheOrGroupsItCannotMap() {
        QueryFilter kindIsNullOrNormal = group(QueryFilter.Logical.OR, leaf(QueryFilter.Field.KIND, QueryFilter.Op.IS_NULL, null), leaf(QueryFilter.Field.KIND, QueryFilter.Op.EQUALS, ExecutionKind.NORMAL));
        QueryFilter labelsOrNamespace = group(QueryFilter.Logical.OR, leaf(QueryFilter.Field.LABELS, QueryFilter.Op.EQUALS, Map.of("team", "data")), leaf(QueryFilter.Field.NAMESPACE, QueryFilter.Op.EQUALS, "company.team"));
        QueryFilter withAndBranch = group(
            QueryFilter.Logical.OR,
            group(QueryFilter.Logical.AND, leaf(QueryFilter.Field.STATE, QueryFilter.Op.EQUALS, "FAILED"), leaf(QueryFilter.Field.FLOW_ID, QueryFilter.Op.EQUALS, "hello")),
            leaf(QueryFilter.Field.STATE, QueryFilter.Op.EQUALS, "SUCCESS")
        );
        List<QueryFilter> filters = List.of(group(QueryFilter.Logical.AND, kindIsNullOrNormal, labelsOrNamespace, withAndBranch));

        IExecutions iExecutions = new IExecutions() {
        };

        var where = iExecutions.whereWithGlobalFilters(filters, null, null, null);

        assertThat(where).singleElement().isInstanceOf(Or.class).extracting("field").isEqualTo(IExecutions.Fields.KIND);
        assertThat(((Or<?>) where.getFirst()).getValues()).hasExactlyElementsOfTypes(IsNull.class, EqualTo.class);
        assertThat(iExecutions.ignoredGlobalFilterFields(filters))
            .containsExactly(QueryFilter.Field.LABELS, QueryFilter.Field.NAMESPACE, QueryFilter.Field.STATE, QueryFilter.Field.FLOW_ID);
    }

    @Test
    void shouldMapKindFilterForExecutions() {
        QueryFilter kindFilter = QueryFilter.builder()
            .field(QueryFilter.Field.KIND)
            .operation(QueryFilter.Op.EQUALS)
            .value(ExecutionKind.PLAYGROUND)
            .build();

        IExecutions iExecutions = new IExecutions() {
        };

        var where = iExecutions.whereWithGlobalFilters(List.of(kindFilter), null, null, null);

        assertThat(where).singleElement().isInstanceOf(EqualTo.class);
        EqualTo<?> equalTo = (EqualTo<?>) where.getFirst();
        assertThat(equalTo.getField()).isEqualTo(IExecutions.Fields.KIND);
        assertThat(equalTo.getValue()).isEqualTo(ExecutionKind.PLAYGROUND.name());
    }

    @Test
    void shouldMapParentIdFilterForExecutions() {
        QueryFilter parentIdFilter = QueryFilter.builder()
            .field(QueryFilter.Field.PARENT_ID)
            .operation(QueryFilter.Op.EQUALS)
            .value("parent-execution-id")
            .build();

        IExecutions iExecutions = new IExecutions() {
        };

        var where = iExecutions.whereWithGlobalFilters(List.of(parentIdFilter), null, null, null);

        assertThat(where).singleElement().isInstanceOf(EqualTo.class);
        EqualTo<?> equalTo = (EqualTo<?>) where.getFirst();
        assertThat(equalTo.getField()).isEqualTo(IExecutions.Fields.PARENT_ID);
        assertThat(equalTo.getValue()).isEqualTo("parent-execution-id");
    }

    @Test
    void shouldMapNamespaceInFilterForTriggers() {
        QueryFilter namespaceInFilter = QueryFilter.builder()
            .field(QueryFilter.Field.NAMESPACE)
            .operation(QueryFilter.Op.IN)
            .value(List.of("company.team"))
            .build();

        ITriggers iTriggers = new ITriggers() {
        };

        var where = iTriggers.whereWithGlobalFilters(List.of(namespaceInFilter), null, null, null);

        assertThat(where).hasSize(1);
        assertThat(where.get(0)).isInstanceOf(In.class);

        In<?> inFilter = (In<?>) where.get(0);
        assertThat(((Enum<?>) inFilter.getField()).name()).isEqualTo(ITriggers.Fields.NAMESPACE.name());
        assertThat(inFilter.getValues()).containsExactly("company.team");
    }

    @Test
    void shouldMapNamespaceInFilterForMetrics() {
        QueryFilter namespaceInFilter = QueryFilter.builder()
            .field(QueryFilter.Field.NAMESPACE)
            .operation(QueryFilter.Op.IN)
            .value(List.of("company.team"))
            .build();

        IMetrics iMetrics = new IMetrics() {
        };

        var where = iMetrics.whereWithGlobalFilters(List.of(namespaceInFilter), null, null, null);

        assertThat(where).hasSize(1);
        assertThat(where.get(0)).isInstanceOf(In.class);

        In<?> inFilter = (In<?>) where.get(0);
        assertThat(((Enum<?>) inFilter.getField()).name()).isEqualTo(IMetrics.Fields.NAMESPACE.name());
        assertThat(inFilter.getValues()).containsExactly("company.team");
    }

    @Test
    void shouldExpandLevelGreaterThanOrEqualToForLogs() {
        QueryFilter levelFilter = QueryFilter.builder()
            .field(QueryFilter.Field.LEVEL)
            .operation(QueryFilter.Op.GREATER_THAN_OR_EQUAL_TO)
            .value(Level.INFO)
            .build();

        ILogs iLogs = new ILogs() {
        };

        var where = iLogs.whereWithGlobalFilters(List.of(levelFilter), null, null, null);

        assertThat(where).hasSize(1);
        assertThat(where.get(0)).isInstanceOf(In.class);

        In<?> inFilter = (In<?>) where.get(0);
        assertThat(((Enum<?>) inFilter.getField()).name()).isEqualTo(ILogs.Fields.LEVEL.name());
        assertThat(inFilter.getValues()).containsExactlyInAnyOrder("INFO", "WARN", "ERROR");
    }

    @Test
    void shouldExpandLevelLessThanOrEqualToForLogs() {
        QueryFilter levelFilter = QueryFilter.builder()
            .field(QueryFilter.Field.LEVEL)
            .operation(QueryFilter.Op.LESS_THAN_OR_EQUAL_TO)
            .value(Level.INFO)
            .build();

        ILogs iLogs = new ILogs() {
        };

        var where = iLogs.whereWithGlobalFilters(List.of(levelFilter), null, null, null);

        assertThat(where).hasSize(1);
        assertThat(where.get(0)).isInstanceOf(In.class);

        In<?> inFilter = (In<?>) where.get(0);
        assertThat(((Enum<?>) inFilter.getField()).name()).isEqualTo(ILogs.Fields.LEVEL.name());
        assertThat(inFilter.getValues()).containsExactlyInAnyOrder("TRACE", "DEBUG", "INFO");
    }

    @Test
    void shouldSupportInForLogs() {
        QueryFilter levelFilter = QueryFilter.builder()
            .field(QueryFilter.Field.LEVEL)
            .operation(QueryFilter.Op.IN)
            .value(Level.INFO)
            .build();

        ILogs iLogs = new ILogs() {
        };

        var where = iLogs.whereWithGlobalFilters(List.of(levelFilter), null, null, null);

        assertThat(where).hasSize(1);
        assertThat(where.get(0)).isInstanceOf(In.class);
        In<?> inFilter = (In<?>) where.get(0);
        assertThat(((Enum<?>) inFilter.getField()).name()).isEqualTo(ILogs.Fields.LEVEL.name());
        assertThat(inFilter.getValues()).containsExactlyInAnyOrder("INFO");

        levelFilter = QueryFilter.builder()
            .field(QueryFilter.Field.LEVEL)
            .operation(QueryFilter.Op.IN)
            .value("INFO,DEBUG")
            .build();

        where = iLogs.whereWithGlobalFilters(List.of(levelFilter), null, null, null);

        assertThat(where).hasSize(1);
        assertThat(where.get(0)).isInstanceOf(In.class);
        inFilter = (In<?>) where.get(0);
        assertThat(((Enum<?>) inFilter.getField()).name()).isEqualTo(ILogs.Fields.LEVEL.name());
        assertThat(inFilter.getValues()).containsExactlyInAnyOrder("INFO", "DEBUG");
    }

    @Test
    void shouldAcceptStringLevelValueForLogs() {
        QueryFilter levelFilter = QueryFilter.builder()
            .field(QueryFilter.Field.LEVEL)
            .operation(QueryFilter.Op.GREATER_THAN_OR_EQUAL_TO)
            .value("WARN")
            .build();

        ILogs iLogs = new ILogs() {
        };

        var where = iLogs.whereWithGlobalFilters(List.of(levelFilter), null, null, null);

        In<?> inFilter = (In<?>) where.get(0);
        assertThat(inFilter.getValues()).containsExactlyInAnyOrder("WARN", "ERROR");
    }

    @Test
    void shouldRejectUnsupportedLevelOperationForLogs() {
        QueryFilter levelFilter = QueryFilter.builder()
            .field(QueryFilter.Field.LEVEL)
            .operation(QueryFilter.Op.EQUALS)
            .value(Level.INFO)
            .build();

        ILogs iLogs = new ILogs() {
        };

        assertThatThrownBy(() -> iLogs.whereWithGlobalFilters(List.of(levelFilter), null, null, null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("LEVEL");
    }

    @Test
    void shouldComposeLevelWithNamespaceAndFlowFiltersForLogs() {
        List<QueryFilter> filters = List.of(
            QueryFilter.builder()
                .field(QueryFilter.Field.NAMESPACE)
                .operation(QueryFilter.Op.IN)
                .value(List.of("company.team"))
                .build(),
            QueryFilter.builder()
                .field(QueryFilter.Field.FLOW_ID)
                .operation(QueryFilter.Op.IN)
                .value(List.of("my-flow"))
                .build(),
            QueryFilter.builder()
                .field(QueryFilter.Field.LEVEL)
                .operation(QueryFilter.Op.GREATER_THAN_OR_EQUAL_TO)
                .value(Level.WARN)
                .build()
        );

        ILogs iLogs = new ILogs() {
        };

        var where = iLogs.whereWithGlobalFilters(filters, null, null, null);

        assertThat(where).hasSize(3);
        assertThat(where).anyMatch(f -> ((Enum<?>) f.getField()).name().equals(ILogs.Fields.NAMESPACE.name()));
        assertThat(where).anyMatch(f -> ((Enum<?>) f.getField()).name().equals(ILogs.Fields.FLOW_ID.name()));

        In<?> levelIn = (In<?>) where.stream()
            .filter(f -> ((Enum<?>) f.getField()).name().equals(ILogs.Fields.LEVEL.name()))
            .findFirst()
            .orElseThrow();
        assertThat(levelIn.getValues()).containsExactlyInAnyOrder("WARN", "ERROR");
    }

    @Test
    void shouldKeepExistingLevelFilterNextToTheGlobalOneForLogs() {
        QueryFilter levelFilter = QueryFilter.builder()
            .field(QueryFilter.Field.LEVEL)
            .operation(QueryFilter.Op.GREATER_THAN_OR_EQUAL_TO)
            .value(Level.ERROR)
            .build();

        var existingLevelFilter = In.<ILogs.Fields> builder()
            .field(ILogs.Fields.LEVEL)
            .values(List.of("TRACE", "DEBUG"))
            .build();

        ILogs iLogs = new ILogs() {
        };

        var where = iLogs.whereWithGlobalFilters(List.of(levelFilter), null, null, List.of(existingLevelFilter));

        assertThat(where).hasSize(2);
        assertThat(where.get(0)).isSameAs(existingLevelFilter);
        In<?> inFilter = (In<?>) where.get(1);
        assertThat(inFilter.getValues()).containsExactly("ERROR");
    }

    private static QueryFilter leaf(QueryFilter.Field field, QueryFilter.Op operation, Object value) {
        return QueryFilter.builder().field(field).operation(operation).value(value).build();
    }

    private static QueryFilter group(QueryFilter.Logical logical, QueryFilter... children) {
        return QueryFilter.builder().logical(logical).children(List.of(children)).build();
    }
}
