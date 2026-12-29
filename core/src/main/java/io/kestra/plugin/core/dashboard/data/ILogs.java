package io.kestra.plugin.core.dashboard.data;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.dashboards.filters.AbstractFilter;
import io.kestra.core.models.dashboards.filters.GreaterThanOrEqualTo;
import io.kestra.core.models.dashboards.filters.LessThanOrEqualTo;

public interface ILogs extends IData<ILogs.Fields> {

    @Override
    default Optional<QueryFilter.Resource> globalFilterResource() {
        return Optional.of(QueryFilter.Resource.LOG);
    }

    default List<AbstractFilter<ILogs.Fields>> whereWithGlobalFilters(List<QueryFilter> filters, ZonedDateTime startDate, ZonedDateTime endDate, List<AbstractFilter<ILogs.Fields>> where) {
        List<AbstractFilter<ILogs.Fields>> updatedWhere = where != null ? new ArrayList<>(where) : new ArrayList<>();

        if (startDate != null || endDate != null) {
            updatedWhere.removeIf(f -> f.getField().equals(Fields.DATE));
            if (startDate != null) {
                updatedWhere.add(GreaterThanOrEqualTo.<Fields> builder().field(Fields.DATE).value(startDate.toInstant()).build());
            }
            if (endDate != null) {
                updatedWhere.add(LessThanOrEqualTo.<Fields> builder().field(Fields.DATE).value(endDate.toInstant()).build());
            }
        }

        return updatedWhere;
    }

    enum Fields {
        NAMESPACE,
        FLOW_ID,
        EXECUTION_ID,
        TASK_ID,
        DATE,
        TASK_RUN_ID,
        ATTEMPT_NUMBER,
        TRIGGER_ID,
        LEVEL,
        MESSAGE
    }
}
