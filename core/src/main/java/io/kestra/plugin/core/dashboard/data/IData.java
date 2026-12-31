package io.kestra.plugin.core.dashboard.data;

import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.dashboards.filters.AbstractFilter;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.TypeConverter;

public interface IData<F extends Enum<F>> {
    /** Applied through the start and end dates rather than through {@link #whereWithGlobalFilters}. */
    Set<QueryFilter.Field> TIME_FILTER_FIELDS = Set.of(QueryFilter.Field.START_DATE, QueryFilter.Field.END_DATE, QueryFilter.Field.TIME_RANGE);
    Set<QueryFilter.Op> UPPER_BOUND_OPERATIONS = Set.of(QueryFilter.Op.LESS_THAN, QueryFilter.Op.LESS_THAN_OR_EQUAL_TO);

    List<AbstractFilter<F>> whereWithGlobalFilters(List<QueryFilter> queryFilterList, ZonedDateTime startDate, ZonedDateTime endDate, List<AbstractFilter<F>> where);

    /**
     * Fields filtered by a duration — an ISO-8601 duration such as {@code PT1S}, or a number of seconds — rather than
     * by the raw number the store persists for them.
     *
     * @see io.kestra.core.models.dashboards.filters.DurationFilters
     */
    default Set<F> durationFields() {
        return Collections.emptySet();
    }

    /** The dashboard filter fields {@link #whereWithGlobalFilters} narrows on; a data source that does not declare them reports none as ignored. */
    default Set<QueryFilter.Field> globalFilterFields() {
        return EnumSet.allOf(QueryFilter.Field.class);
    }

    /**
     * A {@code startDate} filter with an upper-bound operation caps the start date of the rows; it is not the window
     * start, which only the lower-bound {@code startDate} sets.
     */
    static boolean isStartDateUpperBound(QueryFilter filter) {
        return QueryFilter.Field.START_DATE == filter.field() && UPPER_BOUND_OPERATIONS.contains(filter.operation());
    }

    /** Whether {@link #whereWithGlobalFilters} caps the start date of the rows with the upper-bound {@code startDate} filters. */
    default boolean appliesStartDateUpperBound() {
        return false;
    }

    /**
     * The earliest upper-bound {@code startDate} filter this data source applies: the window it reads ends there
     * rather than now, which matters to the bucket size its dates are grouped by.
     */
    default Optional<ZonedDateTime> earliestStartDateUpperBound(List<QueryFilter> filters) {
        if (!appliesStartDateUpperBound()) {
            return Optional.empty();
        }

        return ListUtils.emptyOnNull(filters).stream()
            .filter(IData::isStartDateUpperBound)
            .map(filter -> TypeConverter.toZonedDateTime(filter.value()))
            .min(Comparator.naturalOrder());
    }

    /** The dashboard filter fields this data source leaves out of its query, in the order they were requested. */
    default List<QueryFilter.Field> ignoredGlobalFilterFields(List<QueryFilter> filters) {
        Set<QueryFilter.Field> applied = globalFilterFields();

        return ListUtils.emptyOnNull(filters).stream()
            .filter(filter -> isStartDateUpperBound(filter)
                ? !appliesStartDateUpperBound()
                : !TIME_FILTER_FIELDS.contains(filter.field()) && !applied.contains(filter.field()))
            .map(QueryFilter::field)
            .distinct()
            .toList();
    }
}
