package io.kestra.plugin.core.dashboard.data;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.dashboards.filters.*;

public interface IMetrics extends IData<IMetrics.Fields> {

    @Override
    default Optional<QueryFilter.Resource> globalFilterResource() {
        return Optional.of(QueryFilter.Resource.METRIC);
    }

    default List<AbstractFilter<IMetrics.Fields>> whereWithGlobalFilters(List<QueryFilter> filters, ZonedDateTime startDate, ZonedDateTime endDate,
        List<AbstractFilter<IMetrics.Fields>> where) {
        return where;
    }

    enum Fields {
        NAMESPACE,
        FLOW_ID,
        TASK_ID,
        EXECUTION_ID,
        TASK_RUN_ID,
        TYPE,
        NAME,
        VALUE,
        DATE
    }
}