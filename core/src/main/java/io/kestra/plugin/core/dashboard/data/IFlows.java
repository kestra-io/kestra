package io.kestra.plugin.core.dashboard.data;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.dashboards.filters.AbstractFilter;
import io.kestra.core.utils.ListUtils;

public interface IFlows extends IData<IFlows.Fields> {

    @Override
    default Optional<QueryFilter.Resource> globalFilterResource() {
        return Optional.of(QueryFilter.Resource.FLOW);
    }

    default List<AbstractFilter<IFlows.Fields>> whereWithGlobalFilters(List<QueryFilter> filters, ZonedDateTime startDate, ZonedDateTime endDate, List<AbstractFilter<IFlows.Fields>> where) {
        List<AbstractFilter<IFlows.Fields>> updatedWhere = where != null ? new ArrayList<>(where) : new ArrayList<>();

        if (ListUtils.isEmpty(filters)) {
            return updatedWhere;
        }

        List<QueryFilter> namespaceFilters = filters.stream().filter(f -> f.field().equals(QueryFilter.Field.NAMESPACE)).toList();
        if (!namespaceFilters.isEmpty()) {
            namespaceFilters.forEach(f ->
            {
                updatedWhere.add(f.toDashboardFilterBuilder(IFlows.Fields.NAMESPACE, f.value()));
            });
        }

        return updatedWhere;
    }

    enum Fields {
        ID,
        NAMESPACE,
        REVISION
    }
}
