package io.kestra.plugin.core.dashboard.data;

import java.util.Optional;

import io.kestra.core.models.QueryFilter;

public interface IFlows extends IData<IFlows.Fields> {

    @Override
    default Optional<QueryFilter.Resource> globalFilterResource() {
        return Optional.of(QueryFilter.Resource.FLOW);
    }

    enum Fields {
        ID,
        NAMESPACE,
        REVISION
    }
}
