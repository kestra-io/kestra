package io.kestra.plugin.core.dashboard.data;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.dashboards.filters.AbstractFilter;

public interface IFlows extends IData<IFlows.Fields> {

    @Override
    default Optional<QueryFilter.Resource> globalFilterResource() {
        return Optional.of(QueryFilter.Resource.FLOW);
    }

    default List<AbstractFilter<IFlows.Fields>> whereWithGlobalFilters(List<QueryFilter> filters, ZonedDateTime startDate, ZonedDateTime endDate, List<AbstractFilter<IFlows.Fields>> where) {
        return where;
    }

    enum Fields {
        ID,
        NAMESPACE,
        REVISION
    }
}
