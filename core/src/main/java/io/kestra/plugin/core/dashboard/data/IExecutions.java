package io.kestra.plugin.core.dashboard.data;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.dashboards.filters.AbstractFilter;
import io.kestra.core.models.dashboards.filters.GreaterThanOrEqualTo;
import io.kestra.core.models.dashboards.filters.LessThanOrEqualTo;

public interface IExecutions extends IData<IExecutions.Fields> {
    Set<Fields> DURATION_FIELDS = Set.of(Fields.DURATION);

    @Override
    default Set<Fields> durationFields() {
        return DURATION_FIELDS;
    }

    @Override
    default Optional<QueryFilter.Resource> globalFilterResource() {
        return Optional.of(QueryFilter.Resource.EXECUTION);
    }

    default List<AbstractFilter<Fields>> whereWithGlobalFilters(List<QueryFilter> filters, ZonedDateTime startDate, ZonedDateTime endDate, List<AbstractFilter<Fields>> where) {
        List<AbstractFilter<Fields>> updatedWhere = where != null ? new ArrayList<>(where) : new ArrayList<>();

        if (startDate != null || endDate != null) {
            if (startDate != null) {
                updatedWhere.removeIf(f -> f.getField().equals(Fields.START_DATE));
                updatedWhere.add(GreaterThanOrEqualTo.<Fields> builder().field(Fields.START_DATE).value(startDate.toInstant()).build());
            }
            if (endDate != null) {
                updatedWhere.removeIf(f -> f.getField().equals(Fields.END_DATE));
                updatedWhere.add(LessThanOrEqualTo.<Fields> builder().field(Fields.END_DATE).value(endDate.toInstant()).build());
            }
        }

        return updatedWhere;
    }

    enum Fields {
        ID,
        NAMESPACE,
        FLOW_ID,
        FLOW_REVISION,
        KIND,
        STATE,
        DURATION,
        LABELS,
        START_DATE,
        END_DATE,
        TRIGGER_EXECUTION_ID,
        SCOPE,
        PARENT_ID
    }
}
