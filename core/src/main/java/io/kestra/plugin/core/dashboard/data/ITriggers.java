package io.kestra.plugin.core.dashboard.data;

import java.util.Optional;

import io.kestra.core.models.QueryFilter;

public interface ITriggers extends IData<ITriggers.Fields> {

    @Override
    default Optional<QueryFilter.Resource> globalFilterResource() {
        return Optional.of(QueryFilter.Resource.TRIGGER);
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