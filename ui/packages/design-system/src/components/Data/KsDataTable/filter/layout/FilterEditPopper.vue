<template>
    <div class="edit-popper">
        <FilterHeader
            :class="{divided: valueComponent?.component === FilterMultiSelect}"
            :label="filterKey.label"
            :description="filterKey.description"
            @close="emits('close')"
        >
            <template #trailing>
                <FilterComparatorSelect
                    :shouldShowComparator="isComparatorVisible"
                    :selectedComparator="state.selectedComparator"
                    :filterKey="filterKey"
                    @update:selected-comparator="changeComparator"
                />
            </template>
        </FilterHeader>

        <component
            v-if="valueComponent"
            :is="valueComponent.component"
            v-bind="valueComponent.props"
            v-on="valueComponent.events"
        />

        <FilterFooter
            :footerText
            :timeRangeMode="state.timeRangeMode"
            @reset="resetState"
        />
    </div>
</template>

<script setup lang="ts">
    import {computed, onMounted, reactive, inject, ref, watch} from "vue"
    import {useI18n} from "vue-i18n"
    import {useDebounceFn} from "@vueuse/core"
    import {
        type AppliedFilter,
        type FilterKeyConfig,
        type FilterValue,
        Comparators,
        COMPARATOR_LABELS,
        RANGE_COMPARATORS,
        TEXT_COMPARATORS,
        KV_COMPARATORS,
        NULL_COMPARATORS,
    } from "../utils/filterTypes"
    import {FILTER_CONTEXT_INJECTION_KEY} from "../utils/filterInjectionKeys"
    import {formatFilterDate, formatFilterDateRange, resolveDefaultVisibleValue} from "../utils/filterChipFactory"
    import FilterText from "./FilterText.vue"
    import FilterRadio from "./FilterRadio.vue"
    import FilterFooter from "./FilterFooter.vue"
    import FilterHeader from "./FilterHeader.vue"
    import FilterSelect from "./FilterSelect.vue"
    import FilterKVPairs from "./FilterKVPairs.vue"
    import FilterDateTime from "./FilterDateTime.vue"
    import FilterMultiSelect from "./FilterMultiSelect.vue"
    import FilterNumber from "./FilterNumber.vue"
    import FilterComparatorSelect from "./FilterComparatorSelect.vue"

    const {t} = useI18n({useScope: "global"})

    const RELATIVE_DATE = [
        {label: t("datepicker.last5minutes"), value: "PT5M"},
        {label: t("datepicker.last15minutes"), value: "PT15M"},
        {label: t("datepicker.last1hour"), value: "PT1H"},
        {label: t("datepicker.last12hours"), value: "PT12H"},
        {label: t("datepicker.last24hours"), value: "PT24H"},
        {label: t("datepicker.last48hours"), value: "PT48H"},
        {label: t("datepicker.last7days"), value: "PT168H"},
        {label: t("datepicker.last30days"), value: "PT720H"},
        {label: t("datepicker.last365days"), value: "PT8760H"},
    ]

    const getRelativeDateLabel = (value: string): string => {
        const item = RELATIVE_DATE.find((i) => i.value === value)
        return item ? item.label : value
    }

    const props = defineProps<{
        filter: AppliedFilter;
        filterKey: FilterKeyConfig;
        showComparatorSelection?: boolean;
    }>()

    const emits = defineEmits<{
        close: [];
        remove: [filterId: string];
        update: [filter: AppliedFilter];
    }>()

    const filterContext = inject(FILTER_CONTEXT_INJECTION_KEY)

    const ready = ref(false)

    const state = reactive({
        textValue: "",
        numberValue: "",
        numberRange: [] as string[],
        selectValue: "",
        radioValue: "ALL",
        dateValue: null as Date | null,
        keyValuePair: [] as string[],
        endDateValue: null as Date | null,
        valueOptions: [] as FilterValue[],
        startDateValue: null as Date | null,
        selectedComparator: props.filter.comparator,
        timeRangeMode: "predefined" as "predefined" | "custom",
        dateFilterMode: (props.filter.meta?.dateFilter ?? props.filterKey?.dateFilterOptions?.[0]?.value ?? "") as string,
    })

    const shouldShowComparator = computed(
        () => props.filterKey?.showComparatorSelection ?? props.showComparatorSelection ?? false,
    )

    const isTextOp = computed(() =>
        (TEXT_COMPARATORS.includes(state.selectedComparator) || NULL_COMPARATORS.includes(state.selectedComparator)) && props.filterKey?.key !== "resources",
    )

    const isKVPairFilter = computed(() =>
        props.filterKey?.valueType === "key-value" && !isTextOp.value,
    )

    const isNumberRange = computed(() =>
        props.filterKey?.valueType === "number" && state.selectedComparator === Comparators.BETWEEN,
    )

    const isTimeRange = computed(() =>
        props.filterKey?.key === "timeRange" || props.filterKey?.valueType === "time-range",
    )

    // A custom range is always start <= value <= end, so a comparator would only mislead there.
    const isComparatorVisible = computed(() => {
        const isCustomRange = isTimeRange.value && state.timeRangeMode === "custom"
            && (props.filterKey?.key === "timeRange" || props.filterKey?.customDateMode === "range")
        return shouldShowComparator.value && !isCustomRange
    })

    // Server-side search is opted into by declaring an `options` param on valueProvider.
    const supportsServerSideSearch = computed(() =>
        (props.filterKey?.valueProvider?.length ?? 0) > 0,
    )

    // Range/threshold comparators (GTE/LTE/…) always target one bound value.
    // Other comparators (IN/NOT_IN) are multi-value.
    const effectiveValueType = computed(() => {
        const type = props.filterKey?.valueType
        if (type === "multi-select" && RANGE_COMPARATORS.includes(state.selectedComparator)) {
            return "select"
        }
        return type
    })

    const normalizeKeyValuePairs = (values: string[]) => {
        const pairByKey = new Map<string, string>()
        values.forEach(pair => {
            const separatorIndex = pair.indexOf(":")
            if (separatorIndex <= 0 || separatorIndex === pair.length - 1) return
            pairByKey.set(pair.slice(0, separatorIndex), pair)
        })
        return [...pairByKey.values()]
    }

    const changeComparator = (comparator: AppliedFilter["comparator"]) => {
        if (props.filterKey?.valueType === "key-value"
            && comparator !== Comparators.IN
            && comparator !== Comparators.NOT_IN) {
            state.keyValuePair = normalizeKeyValuePairs(state.keyValuePair)
        }
        if (props.filterKey?.allowCustomValue) {
            state.textValue = state.selectValue = isTextOp.value ? state.textValue : state.selectValue
        }
        state.selectedComparator = comparator
    }

    const valueComponent = computed(() => {
        if (isTextOp.value) {
            return {
                component: FilterText,
                props: {textValue: state.textValue, label: props.filterKey?.label},
                events: {"update:text-value": (value: string) => (state.textValue = value)},
            }
        }

        // Key-value pair filters (details, labels)
        if (isKVPairFilter.value) {
            return {
                component: FilterKVPairs,
                props: {modelValue: state.keyValuePair, comparator: state.selectedComparator},
                events: {"update:modelValue": (value: string[]) => (state.keyValuePair = value)},
            }
        }

        // valueType drives component selection
        const componentConfigs = {
            select: {
                component: FilterSelect,
                props: {
                    modelValue: state.selectValue,
                    options: state.valueOptions,
                    label: props.filterKey?.label,
                    filterKey: props.filterKey,
                    timeRangeMode: state.timeRangeMode,
                    startDateValue: state.startDateValue,
                    endDateValue: state.endDateValue,
                    dateFilterMode: state.dateFilterMode,
                },
                events: {
                    "update:modelValue": (value: string) => (state.selectValue = value),
                    "update:timeRangeMode": (value: "predefined" | "custom") =>
                        (state.timeRangeMode = value),
                    "update:startDateValue": (value: Date | null) =>
                        (state.startDateValue = value),
                    "update:endDateValue": (value: Date | null) => (state.endDateValue = value),
                    "update:dateFilterMode": (value: string) => (state.dateFilterMode = value),
                    "update:search": (value: string) => loadValueOptions(value),
                },
            },
            text: {
                component: FilterText,
                props: {
                    textValue: state.textValue,
                    label: props.filterKey?.label,
                },
                events: {
                    "update:text-value": (value: string) => (state.textValue = value),
                },
            },
            "multi-select": {
                component: FilterMultiSelect,
                props: {
                    modelValue: state.keyValuePair,
                    options: state.valueOptions,
                    label: props.filterKey?.label,
                    filterKey: props.filterKey?.key,
                    serverSideSearch: supportsServerSideSearch.value,
                },
                events: {
                    "update:modelValue": (value: string[]) => (state.keyValuePair = value),
                    "update:search": (value: string) => onSearchChange(value),
                },
            },
            number: {
                component: FilterNumber,
                props: {
                    modelValue: isNumberRange.value ? state.numberRange : state.numberValue,
                    range: isNumberRange.value,
                    label: props.filterKey?.label,
                },
                events: {
                    "update:modelValue": (value: string | string[]) => {
                        if (Array.isArray(value)) state.numberRange = value
                        else state.numberValue = value
                    },
                },
            },
            date: {
                component: FilterDateTime,
                props: {
                    dateValue: state.dateValue,
                    label: props.filterKey?.label,
                },
                events: {
                    "update:date-value": (value: Date | null) => (state.dateValue = value),
                },
            },
            radio: {
                component: FilterRadio,
                props: {
                    modelValue: state.radioValue,
                    options: state.valueOptions,
                    allLabel: props.filterKey.allLabel,
                    allDescription: props.filterKey.allDescription,
                },
                events: {
                    "update:modelValue": (value: string) => (state.radioValue = value),
                },
            },
        }

        const valueType = props.filterKey.valueType === "time-range" ? "select" : effectiveValueType.value

        return (
            componentConfigs[valueType as keyof typeof componentConfigs] || null
        )
    })

    const footerText = computed(() => {
        if (isTextOp.value) return state.textValue ?? ""

        if (isKVPairFilter.value && props.filterKey?.key === "labels") {
            return t("filter.kv_pair_selected", {count: state.keyValuePair.length})
        }

        switch (effectiveValueType.value) {
        case "multi-select":
            return `${state.keyValuePair.length} ${props.filterKey?.label} selected`
        case "number":
            return getFilterValue()?.label ?? ""
        case "select":
            if (state.selectValue) {
                const option = state.valueOptions?.find(opt => opt.value === state.selectValue)
                return option ? option.label : state.selectValue
            }
            return ""
        case "radio":
            return state.radioValue === "ALL"
                ? t("filter.option_selected", {label: props.filterKey.allLabel ?? t("filter.hierarchy.all")})
                : state.radioValue
        default:
            return ""
        }
    })

    const resetState = () => {
        const defaultFilter = filterContext?.hasPreApplied(props.filterKey.key)
            ? filterContext?.getPreApplied(props.filterKey.key)
            : null

        if (defaultFilter) {
            initializeStateFromFilter(defaultFilter)
            return
        }

        const defaultValue = filterContext
            ? filterContext.getDefaultValue(props.filterKey)
            : resolveDefaultVisibleValue(props.filterKey)

        Object.assign(state, {
            textValue: typeof defaultValue === "string" ? defaultValue : "",
            numberValue: typeof defaultValue === "string" ? defaultValue : "",
            numberRange: [],
            selectValue: typeof defaultValue === "string" ? defaultValue : "",
            keyValuePair: Array.isArray(defaultValue) ? [...defaultValue] : [],
            radioValue: "ALL",
            dateValue: null,
            timeRangeMode: "predefined",
            startDateValue: null,
            endDateValue: null,
            dateFilterMode: props.filterKey?.dateFilterOptions?.[0]?.value ?? "",
        })
    }

    const getFilterValue = () => {
        if (isTextOp.value) {
            return {value: state.textValue, label: state.textValue}
        }
        if (isKVPairFilter.value) {
            return {
                value: state.keyValuePair,
                label: state.keyValuePair[0] || "",
            }
        }

        switch (effectiveValueType.value) {
        case "text":
            return {value: state.textValue, label: state.textValue}
        case "number": {
            if (!isNumberRange.value) return {value: state.numberValue, label: state.numberValue}
            const [min = "", max = ""] = state.numberRange
            // A between needs both bounds in order; until then it stays empty so it is not applied.
            return min !== "" && max !== "" && Number(min) <= Number(max)
                ? {value: [min, max], label: `${min} - ${max}`}
                : {value: [], label: ""}
        }
        case "select":
            if (props.filterKey?.key === "timeRange" && state.timeRangeMode === "custom") {
                const startDate = state.startDateValue ?? new Date()
                const endDate = state.endDateValue ?? new Date()
                return {
                    value: {startDate, endDate},
                    label: formatFilterDateRange(startDate, endDate),
                    meta: state.dateFilterMode ? {dateFilter: state.dateFilterMode} : undefined,
                }
            }
            return {
                value: state.selectValue,
                label:
                    state.valueOptions?.find(opt => opt.value === state.selectValue)
                        ?.label || state.selectValue,
                meta: props.filterKey?.key === "timeRange" && state.dateFilterMode
                    ? {dateFilter: state.dateFilterMode}
                    : undefined,
            }
        case "time-range":
            if (state.timeRangeMode === "custom") {
                const startDate = state.startDateValue ?? new Date()
                const endDate = state.endDateValue ?? new Date()
                return {
                    value: {startDate, endDate},
                    label: formatFilterDateRange(startDate, endDate),
                }
            }
            return {
                value: state.selectValue,
                label:
                    state.valueOptions?.find(opt => opt.value === state.selectValue)
                        ?.label || state.selectValue,
            }
        case "multi-select":
            return {
                value: state.keyValuePair,
                label: state.keyValuePair
                    .map(val =>
                        state.valueOptions?.find(opt => opt.value === val)?.label ?? val,
                    )
                    .join(", "),
            }
        case "date":
            return {
                value: state.dateValue ?? "",
                label: state.dateValue ? formatFilterDate(state.dateValue) : "",
            }
        case "radio":
            if (state.radioValue === "ALL") return null
            return {value: state.radioValue, label: state.radioValue}
        default:
            return null
        }
    }

    const emptyValueForType = (): AppliedFilter["value"] => {
        const type = effectiveValueType.value
        return type === "multi-select" || type === "key-value" ? [] : ""
    }

    // Live apply: every change emits `update` immediately (no Apply button). The popover stays
    // open and is closed by the user (X / overlay); empty filters are cleaned up on close by the
    // parent. Text inputs are debounced by the caller; time-range custom waits for both ends.
    const applyLive = () => {
        if (!ready.value || !state.selectedComparator) return

        // A custom range needs at least one bound to be worth applying; the other bound
        // defaults to now (getFilterValue) so typing just a Start or End date applies immediately.
        if (isTimeRange.value && state.timeRangeMode === "custom"
            && !state.startDateValue && !state.endDateValue) {
            return
        }

        // An inverted range is rejected by the API with a 422, so it is never applied. It compares
        // the bounds getFilterValue will send, since an end left unset still defaults to now.
        if (isTimeRange.value && state.timeRangeMode === "custom") {
            const now = new Date()
            if ((state.startDateValue ?? now) > (state.endDateValue ?? now)) {
                return
            }
        }

        const filterData = getFilterValue()
        const updatedFilter: AppliedFilter = {
            ...props.filter,
            comparator: state.selectedComparator,
            comparatorLabel: props.filterKey?.comparatorLabels?.[state.selectedComparator] ?? COMPARATOR_LABELS[state.selectedComparator],
            value: filterData ? filterData.value : emptyValueForType(),
            valueLabel: filterData ? filterData.label : "",
        }

        if (filterData?.meta !== undefined) {
            updatedFilter.meta = filterData.meta
        } else if (props.filterKey?.key !== "timeRange") {
            delete updatedFilter.meta
        }

        if (props.filterKey?.keyLabelProvider) {
            updatedFilter.keyLabel = props.filterKey.keyLabelProvider(filterData?.meta)
        }

        emits("update", updatedFilter)
    }

    const initializeStateFromFilter = (filter: AppliedFilter) => {
        state.selectedComparator = filter.comparator

        if (props.filterKey?.dateFilterOptions?.length) {
            state.dateFilterMode = filter.meta?.dateFilter
                ?? props.filterKey.dateFilterOptions[0]?.value
                ?? ""
        }

        if (
            isTimeRange.value &&
            typeof filter.value === "object" &&
            filter.value !== null &&
            "startDate" in filter.value
        ) {
            state.timeRangeMode = "custom"
            const dateRange = filter.value as {startDate: Date; endDate: Date}
            state.startDateValue = dateRange.startDate
            state.endDateValue = dateRange.endDate
        } else {
            state.timeRangeMode = "predefined"
            state.startDateValue = null
            state.endDateValue = null
        }

        const isTextOpLocal = (TEXT_COMPARATORS.includes(filter.comparator) || NULL_COMPARATORS.includes(filter.comparator)) && props.filterKey?.key !== "resources"
        const isKVPair = props.filterKey?.valueType === "key-value" || (props.filterKey?.key === "labels" && KV_COMPARATORS.includes(filter.comparator))

        if (isTextOpLocal) {
            state.textValue = typeof filter.value === "string" ? filter.value : ""
        } else if (isKVPair) {
            state.keyValuePair = Array.isArray(filter.value)
                ? filter.value
                : typeof filter.value === "string"
                    ? [filter.value]
                    : []
        } else {
            switch (effectiveValueType.value) {
            case "text":
                state.textValue = typeof filter.value === "string" ? filter.value : ""
                break
            case "number":
                state.numberValue = typeof filter.value === "string" ? filter.value : ""
                state.numberRange = Array.isArray(filter.value) ? [...filter.value] : []
                break
            case "multi-select":
                state.keyValuePair = Array.isArray(filter.value) ? filter.value : []
                break
            case "select":
            case "time-range":
                state.selectValue =
                    typeof filter.value === "string" &&
                    (props.filterKey?.allowCustomValue || state.valueOptions.find(option => option.value === filter.value))
                        ? filter.value
                        : ""
                break
            case "date":
                state.dateValue = filter.value instanceof Date
                    ? filter.value
                    : typeof filter.value === "string"
                        ? new Date(filter.value)
                        : null
                break
            case "radio":
                state.radioValue = typeof filter.value === "string" && state.valueOptions.some(option => option.value === filter.value)
                    ? filter.value
                    : "ALL"
                break
            }
        }
    }

    let optionsSequence = 0

    const loadValueOptions = async (search?: string) => {
        if (!props.filterKey?.valueProvider) return

        const sequence = ++optionsSequence
        const meta = state.dateFilterMode ? {dateFilter: state.dateFilterMode} : undefined
        const valueOptions = await props.filterKey.valueProvider({search, meta})
        if (sequence !== optionsSequence) return
        state.valueOptions = valueOptions

        if (
            isTimeRange.value &&
            typeof props.filter.value === "string"
        ) {
            const currentValue = props.filter.value
            const exists = state.valueOptions.some(
                option => option.value === currentValue,
            )
            if (!exists && /^P(T?\d+[HMD]|\d+[YMDW])/.test(currentValue)) {
                state.valueOptions.push({
                    value: currentValue,
                    label: getRelativeDateLabel(currentValue),
                })
            }
        }
    }

    let searchDebounceHandle: ReturnType<typeof setTimeout> | null = null
    const onSearchChange = (search: string) => {
        if (!supportsServerSideSearch.value) return
        if (searchDebounceHandle) clearTimeout(searchDebounceHandle)
        searchDebounceHandle = setTimeout(() => {
            loadValueOptions(search)
        }, 250)
    }

    const initializeFilter = async () => {
        state.selectedComparator = shouldShowComparator.value
            ? props.filter.comparator
            : props.filterKey.comparators[0]
        await loadValueOptions()
        initializeStateFromFilter(props.filter)
    }

    onMounted(async () => {
        await initializeFilter()
        ready.value = true
    })

    // When the "Apply to" segmented selector flips, refresh the dropdown options so providers can
    // vary labels by the chosen date field. Cheap for filters with dateFilterOptions (relative dates
    // are hardcoded); skipped entirely for filters without dateFilterOptions since dateFilterMode
    // never changes there.
    watch(
        () => state.dateFilterMode,
        async () => { await loadValueOptions(); applyLive() },
    )

    const debouncedApplyLive = useDebounceFn(applyLive, 400)

    watch([() => state.textValue, () => state.numberValue, () => state.numberRange], () => debouncedApplyLive())

    watch([
        () => state.selectValue,
        () => state.keyValuePair,
        () => state.radioValue,
        () => state.dateValue,
        () => state.selectedComparator,
        () => state.startDateValue,
        () => state.endDateValue,
        () => state.timeRangeMode,
    ], () => applyLive())
</script>

<style scoped>
.filter-header.divided {
    padding-bottom: var(--ks-spacing-3);
    border-bottom: 1px solid var(--ks-border-default);
}
</style>
