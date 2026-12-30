package io.kestra.plugin.core.dashboard.data;

import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.dashboards.filters.AbstractFilter;
import io.kestra.core.utils.ListUtils;

public interface IData<F extends Enum<F>> {
    /** Applied through the start and end dates rather than as dashboard filters. */
    Set<QueryFilter.Field> TIME_FILTER_FIELDS = Set.of(QueryFilter.Field.START_DATE, QueryFilter.Field.END_DATE, QueryFilter.Field.TIME_RANGE);

    default List<AbstractFilter<F>> whereWithDateRange(ZonedDateTime startDate, ZonedDateTime endDate, List<AbstractFilter<F>> where) {
        return where;
    }

    /**
     * Fields filtered by a duration — an ISO-8601 duration such as {@code PT1S}, or a number of seconds — rather than
     * by the raw number the store persists for them.
     *
     * @see io.kestra.core.models.dashboards.filters.DurationFilters
     */
    default Set<F> durationFields() {
        return Collections.emptySet();
    }

    /** The search resource whose fields bound the dashboard filters this data source applies, empty when it applies none. */
    Optional<QueryFilter.Resource> globalFilterResource();

    /** Fields of the {@link #globalFilterResource()} that this data source cannot apply; they are reported as ignored. */
    default Set<QueryFilter.Field> excludedGlobalFilterFields() {
        return Set.of();
    }

    /** The dashboard filters to apply, without the time ones; an AND/OR group is kept only when all its fields are supported. */
    default List<QueryFilter> applicableGlobalFilters(List<QueryFilter> filters) {
        Set<QueryFilter.Field> supported = supportedGlobalFilterFields();

        return ListUtils.emptyOnNull(filters).stream()
            .filter(filter -> isApplicable(filter, supported))
            .toList();
    }

    /** The dashboard filter fields this data source leaves out of its query, in the order they were requested. */
    default List<QueryFilter.Field> ignoredGlobalFilterFields(List<QueryFilter> filters) {
        Set<QueryFilter.Field> supported = supportedGlobalFilterFields();

        return ListUtils.emptyOnNull(filters).stream()
            .filter(filter -> !isApplicable(filter, supported))
            .flatMap(IData::leafFields)
            .filter(field -> !TIME_FILTER_FIELDS.contains(field))
            .distinct()
            .toList();
    }

    private Set<QueryFilter.Field> supportedGlobalFilterFields() {
        Set<QueryFilter.Field> excluded = excludedGlobalFilterFields();

        return globalFilterResource()
            .map(resource -> resource.supportedField().stream()
                .filter(field -> !TIME_FILTER_FIELDS.contains(field) && !excluded.contains(field))
                .collect(Collectors.toSet()))
            .orElse(Set.of());
    }

    private static boolean isApplicable(QueryFilter filter, Set<QueryFilter.Field> supported) {
        return leafFields(filter).allMatch(supported::contains);
    }

    private static Stream<QueryFilter.Field> leafFields(QueryFilter filter) {
        return filter.isNode() ? filter.children().stream().flatMap(IData::leafFields) : Stream.of(filter.field());
    }
}
