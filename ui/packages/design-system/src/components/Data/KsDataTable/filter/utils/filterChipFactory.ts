import {
    type AppliedFilter,
    type FilterKeyConfig,
    COMPARATOR_LABELS,
    Comparators,
    KV_COMPARATORS,
    RANGE_COMPARATORS,
    TEXT_COMPARATORS,
    isPickableKey,
} from "./filterTypes"
import {type DecodedParam, keyOfComparator} from "./helpers"
import {TIME_RANGE_KEY} from "./constants"
import {normalizeRelativeDate} from "./relativeDates"
import {dateFilter} from "../../../../../utils/date"

/** Single absolute date in the Settings timezone (date only). */
export const formatFilterDate = (date: Date): string => dateFilter(date, "ll")

/** Absolute range in the Settings timezone, matching Timeline readout ("lll"). */
export const formatFilterDateRange = (startDate: Date, endDate: Date): string =>
    `${dateFilter(startDate, "lll")} - ${dateFilter(endDate, "lll")}`

export const buildNewFilter = (key: FilterKeyConfig): AppliedFilter | null => {
    const comparator = key.comparators?.[0]
    if (!comparator) return null
    return {
        id: `${key.key}-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
        key: key.key,
        keyLabel: key.label,
        comparator,
        comparatorLabel: COMPARATOR_LABELS[comparator],
        value: [],
        valueLabel: "",
    }
}

export const createAppliedFilter = (
    key: string,
    config: FilterKeyConfig | undefined,
    comparator: Comparators,
    value: AppliedFilter["value"],
    valueLabel: string,
    idSuffix: string,
    meta?: Record<string, string>,
): AppliedFilter => ({
    id: `${key}-${idSuffix}-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`,
    key,
    keyLabel: config?.keyLabelProvider ? config.keyLabelProvider(meta) : (config?.label ?? key),
    comparator,
    comparatorLabel: config?.comparatorLabels?.[comparator] ?? COMPARATOR_LABELS[comparator],
    value,
    valueLabel,
    ...(meta ? {meta} : {}),
})

/**
 * True when a filter value is a date range ({@code {startDate, endDate}}).
 * Range filters render a localized "between" comparator label at display time
 * (see {@code FilterChip.vue}/{@code SaveFilters.vue}) rather than baking an
 * untranslatable English string into the model here.
 */
export const isDateRangeValue = (
    value: AppliedFilter["value"],
): value is {startDate: Date; endDate: Date} =>
    !!value && typeof value === "object" && "startDate" in value && "endDate" in value

export const createTimeRangeFilter = (
    config: FilterKeyConfig,
    startDate: Date,
    endDate: Date,
    comparator = Comparators.EQUALS,
    meta?: Record<string, string>,
): AppliedFilter =>
    createAppliedFilter(
        TIME_RANGE_KEY,
        config,
        comparator,
        {startDate, endDate},
        formatFilterDateRange(startDate, endDate),
        keyOfComparator(comparator),
        meta,
    )

export const createCustomRangeFilter = (
    key: string,
    config: FilterKeyConfig,
    startDate: Date,
    endDate: Date,
    comparator = Comparators.GREATER_THAN_OR_EQUAL_TO,
    meta?: Record<string, string>,
): AppliedFilter =>
    createAppliedFilter(
        key,
        config,
        comparator,
        {startDate, endDate},
        formatFilterDateRange(startDate, endDate),
        keyOfComparator(comparator),
        meta,
    )

export const createNumberRangeFilter = (
    key: string,
    config: FilterKeyConfig,
    min: string,
    max: string,
): AppliedFilter =>
    createAppliedFilter(key, config, Comparators.BETWEEN, [min, max], `${min} - ${max}`, keyOfComparator(Comparators.BETWEEN))

export const processFieldValue = (
    config: FilterKeyConfig,
    params: DecodedParam[],
    comparator: Comparators,
): {value: AppliedFilter["value"]; valueLabel: string} => {
    const isTextOp = TEXT_COMPARATORS.includes(comparator)
    // Range/threshold comparators (GTE/LTE/…) always target one bound value.
    // Other comparators (IN/NOT_IN) are multi-value.
    const isSingleValueOp = isTextOp || RANGE_COMPARATORS.includes(comparator)

    if (config?.valueType === "key-value" && KV_COMPARATORS.includes(comparator)) {
        const combinedValue = params.flatMap(p => Array.isArray(p?.value) ? p.value : [p?.value as string])
        return {
            value: combinedValue,
            valueLabel: combinedValue.length > 1
                ? `${combinedValue[0]} +${combinedValue.length - 1}`
                : combinedValue[0] ?? "",
        }
    }

    if (config?.valueType === "multi-select" && !isSingleValueOp) {
        const combinedValue = params.flatMap(p =>
            Array.isArray(p?.value) ? p.value : (p?.value as string)?.split(",") ?? [],
        )
        return {
            value: combinedValue,
            valueLabel: combinedValue.join(", "),
        }
    }

    let value: AppliedFilter["value"] = Array.isArray(params[0]?.value)
        ? params[0].value[0]
        : (params[0]?.value as string)

    if (config?.valueType === "date" && typeof value === "string") {
        value = new Date(value)
    } else if (config?.valueType === "time-range" && typeof value === "string") {
        // Predefined relative durations start with "P" and stay durations, normalized to the
        // spelling the option lists and the API use; anything else is a custom absolute date.
        value = /^P/i.test(value) ? normalizeRelativeDate(value) : new Date(value)
    }

    return {
        value,
        valueLabel: value instanceof Date ? formatFilterDate(value) : String(value),
    }
}

export const resolveDefaultVisibleValue = (key: FilterKeyConfig): AppliedFilter["value"] => {
    const value = typeof key.defaultValue === "function"
        ? key.defaultValue()
        : key.defaultValue
    if (value !== undefined) return value
    return key.valueType === "multi-select" ? [] : ""
}

export const defaultVisibleValueLabel = (value: AppliedFilter["value"]): string => {
    if (Array.isArray(value)) return value.join(", ")
    if (value && typeof value === "object" && "startDate" in value && "endDate" in value) {
        return formatFilterDateRange(value.startDate, value.endDate)
    }
    if (value instanceof Date) return formatFilterDate(value)
    return value?.toString?.() ?? ""
}

export const createDefaultVisibleFilters = (
    configKeys: FilterKeyConfig[] | undefined,
    excludedKeys: Set<string>,
    dismissedKeys: Set<string>,
): AppliedFilter[] =>
    configKeys
        ?.filter(key =>
            key.visibleByDefault
            && !excludedKeys.has(key.key)
            && !dismissedKeys.has(key.key),
        )
        .map(key => {
            const comparator = key.comparators[0] ?? Comparators.EQUALS
            const value = resolveDefaultVisibleValue(key)
            const valueLabel = defaultVisibleValueLabel(value)
            return {
                ...createAppliedFilter(key.key, key, comparator, value, valueLabel, "default"),
                isDefaultVisible: true,
            } as AppliedFilter
        }) ?? []

export const pickStarterField = (
    allKeys: FilterKeyConfig[],
    usedFilters: {key: string; comparator: Comparators}[],
): {key: FilterKeyConfig; comparator: Comparators} | null => {
    const groupable = allKeys.filter((k) => k.groupable !== false && isPickableKey(k) && k.comparators?.length)
    if (groupable.length === 0) return null

    const usedKeys = new Set(usedFilters.map((f) => f.key))
    const usedPairs = new Set(usedFilters.map((f) => `${f.key}::${f.comparator}`))

    const freshKey = groupable.find((k) => !usedKeys.has(k.key))
    if (freshKey) return {key: freshKey, comparator: freshKey.comparators[0]}

    for (const key of groupable) {
        const comparator = key.comparators.find((c) => !usedPairs.has(`${key.key}::${c}`))
        if (comparator) return {key, comparator}
    }

    return {key: groupable[0], comparator: groupable[0].comparators[0]}
}
