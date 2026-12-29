package io.kestra.plugin.core.dashboard.data;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.dashboards.filters.AbstractFilter;

public interface ITriggers extends IData<ITriggers.Fields> {

    @Override
    default Optional<QueryFilter.Resource> globalFilterResource() {
        return Optional.of(QueryFilter.Resource.TRIGGER);
    }

    default List<AbstractFilter<ITriggers.Fields>> whereWithGlobalFilters(List<QueryFilter> filters, ZonedDateTime startDate, ZonedDateTime endDate,
        List<AbstractFilter<ITriggers.Fields>> where) {
        return where;
    }

    enum Fields {
        ID,
        NAMESPACE,
        FLOW_ID,
        TRIGGER_ID,
        EXECUTION_ID,
        NEXT_EXECUTION_DATE,
        WORKER_ID, 
        DISABLED
    }
}