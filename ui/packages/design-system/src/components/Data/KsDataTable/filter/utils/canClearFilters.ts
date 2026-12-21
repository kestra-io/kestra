import {normalizeRelativeDate} from "./relativeDates"
import type {AppliedFilter, FilterConfiguration, FilterGroup, FilterKeyConfig} from "./filterTypes"

const hasFilterValue = (value: AppliedFilter["value"]): boolean => {
    if (Array.isArray(value)) return value.length > 0
    if (value == null) return false
    if (typeof value === "string") return value !== ""
    return true
}

const isAtClearedDefault = (filter: AppliedFilter, keyConfig: FilterKeyConfig | undefined): boolean => {
    if (!keyConfig) return false

    if (keyConfig.clearedValue !== undefined) {
        if (filter.comparator !== keyConfig.comparators[0]) return false
        const defaultDateFilter = keyConfig.dateFilterOptions?.[0]?.value
        if (filter.meta?.dateFilter && filter.meta.dateFilter !== defaultDateFilter) return false
        return typeof filter.value === "string"
            && normalizeRelativeDate(filter.value) === normalizeRelativeDate(keyConfig.clearedValue)
    }

    return Boolean(keyConfig.visibleByDefault) && !hasFilterValue(filter.value)
}

export const canClearFilters = ({
    appliedFilters,
    groups,
    configuration,
    searchQuery,
}: {
    appliedFilters: AppliedFilter[];
    groups: FilterGroup[];
    configuration: FilterConfiguration;
    searchQuery: string;
}): boolean => {
    if (searchQuery) return true
    if (groups.length > 1 || groups.some(group => group.kind === "wrapper")) return true

    const keysByKey = new Map((configuration.keys ?? []).map(key => [key.key, key]))
    return appliedFilters.some(filter => !isAtClearedDefault(filter, keysByKey.get(filter.key)))
}
