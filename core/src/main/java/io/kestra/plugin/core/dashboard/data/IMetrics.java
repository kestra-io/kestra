package io.kestra.plugin.core.dashboard.data;

import java.util.Optional;

import io.kestra.core.models.QueryFilter;

public interface IMetrics extends IData<IMetrics.Fields> {

    @Override
    default Optional<QueryFilter.Resource> globalFilterResource() {
        return Optional.of(QueryFilter.Resource.METRIC);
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