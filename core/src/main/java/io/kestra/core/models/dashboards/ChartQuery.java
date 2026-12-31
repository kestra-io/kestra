package io.kestra.core.models.dashboards;

import java.time.ZonedDateTime;
import java.util.List;

import io.kestra.core.models.QueryFilter;

import io.micronaut.data.model.Pageable;
import jakarta.annotation.Nullable;

/**
 * What a chart asks of its data source.
 *
 * @param globalFilters the dashboard filters, restricted to the fields the data source's resource supports and
 *                      excluding time fields (carried by {@code startDate} and {@code endDate}); implementers must
 *                      apply every one of them
 */
public record ChartQuery(
    @Nullable String tenantId,
    List<QueryFilter> globalFilters,
    @Nullable ZonedDateTime startDate,
    @Nullable ZonedDateTime endDate,
    @Nullable Pageable pageable) {

    public ChartQuery {
        globalFilters = globalFilters == null ? List.of() : globalFilters;
    }

    public ChartQuery withGlobalFilters(List<QueryFilter> globalFilters) {
        return new ChartQuery(tenantId, globalFilters, startDate, endDate, pageable);
    }
}
