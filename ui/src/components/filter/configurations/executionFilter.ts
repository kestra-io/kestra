import {computed, ComputedRef} from "vue"
import {FilterConfiguration, Comparators, FilterMeta} from "@kestra-io/design-system"
import {useMiscStore} from "override/stores/misc"
import {defaultTimeRange} from "../../executions/timeRangeWiden"
import {useExecutionsStore} from "../../../stores/executions"
import {useValues} from "../composables/useValues"
import {useI18n} from "vue-i18n"
import {useRoute} from "vue-router"
import {labelComparatorLabels} from "./labelComparatorLabels"
import {routeFamily} from "../../../utils/routeFamily"
import {keepTopLevelFilters} from "../../../utils/queryFilters"
import {namespaceValueProvider} from "./namespaceValueProvider"
import {ORIGIN_FILTER_KEY} from "../../../utils/executionOrigin"

/**
 * Applied filters forwarded to the flowId option lookup to narrow it by what the list already shows.
 *
 * Only the namespace-bearing filters are forwarded so existing indices should be used.
 * Everything else is deliberately left out.
 */
const FLOW_ID_NARROWING_FIELDS = ["namespace", "scope"]

export const useExecutionFilter = (): ComputedRef<FilterConfiguration> => {
    const {t} = useI18n()
    const miscStore = useMiscStore()
    const route = useRoute()

    return computed(() => {
        return {
            title: t("filter.titles.execution_filters"),
            searchPlaceholder: t("filter.search_placeholders.search_executions"),
            keys: [
                ...(routeFamily(route.name) !== "namespaces/update" ? [
                    {
                        key: "namespace",
                        label: t("filter.namespace.label"),
                        description: t("filter.namespace.description"),
                        comparators: [
                            Comparators.IN,
                            Comparators.NOT_IN,
                            Comparators.CONTAINS,
                            Comparators.PREFIX,
                        ],
                        valueType: "multi-select" as const,
                        valueProvider: namespaceValueProvider(),
                    },
                ] : []) as FilterConfiguration["keys"],
                ...(routeFamily(route.name) !== "flows/update" ? [{
                    key: "flowId",
                    label: t("filter.flowId.label"),
                    description: t("filter.flowId.description"),
                    comparators: [
                        Comparators.IN,
                        Comparators.NOT_IN,
                        Comparators.EQUALS,
                        Comparators.CONTAINS,
                        Comparators.STARTS_WITH,
                        Comparators.ENDS_WITH,
                    ],
                    valueType: "multi-select" as const,
                    valueProvider: async (options?: {search?: string}) => {
                        const search = options?.search?.trim()
                        const ids = await useExecutionsStore().findDistinctFieldValues({
                            field: "flowId",
                            filters: {
                                ...keepTopLevelFilters(route.query, FLOW_ID_NARROWING_FIELDS),
                                ...(search ? {"filters[flowId][CONTAINS]": search} : {}),
                            },
                            size: 100,
                        })
                        return ids.map(id => ({label: id, value: id}))
                    },
                    showComparatorSelection: true,
                }] : []) as FilterConfiguration["keys"],
                {
                    key: "kind",
                    label: t("filter.kind.label"),
                    description: t("filter.kind.description"),
                    comparators: [Comparators.EQUALS],
                    valueType: "radio",
                    allLabel: t("filter.execution_kind.standard"),
                    allDescription: t("filter.execution_kind.standard_description"),
                    valueProvider: async () => {
                        const {VALUES} = useValues("executions", t)
                        return VALUES.KINDS.filter(kind => kind.value !== "NORMAL")
                    },
                },
                {
                    key: "state",
                    label: t("filter.state.label"),
                    description: t("filter.state.description"),
                    comparators: [Comparators.IN, Comparators.NOT_IN],
                    valueType: "multi-select",
                    valueProvider: async () => {
                        const {VALUES} = useValues("executions", t)
                        return VALUES.EXECUTION_STATES
                    },
                    showComparatorSelection: true,
                    visibleByDefault: true,
                    colored: true,
                },
                {
                    key: ORIGIN_FILTER_KEY,
                    label: t("filter.origin.label"),
                    description: t("filter.origin.description"),
                    comparators: [Comparators.IN, Comparators.NOT_IN],
                    valueType: "multi-select",
                    valueProvider: async () => {
                        const {VALUES} = useValues("executions", t)
                        return VALUES.ORIGINS
                    },
                    showComparatorSelection: true,
                },
                {
                    key: "scope",
                    label: t("filter.scope.label"),
                    description: t("filter.scope.description"),
                    comparators: [Comparators.IN, Comparators.NOT_IN],
                    valueType: "multi-select",
                    valueProvider: async () => {
                        const {VALUES} = useValues("executions", t)
                        return VALUES.SCOPES
                    },
                    showComparatorSelection: false,
                    hidden: true,
                },
                {
                    key: "childFilter",
                    label: t("filter.childFilter.label"),
                    description: t("filter.childFilter.description"),
                    comparators: [Comparators.EQUALS],
                    valueType: "radio",
                    valueProvider: async () => {
                        const {VALUES} = useValues("executions", t)
                        return VALUES.CHILDS
                    },
                },
                {
                    key: "timeRange",
                    label: t("filter.timeRange.label"),
                    description: t("filter.timeRange.description"),
                    comparators: [Comparators.EQUALS],
                    valueType: "select",
                    groupable: false,
                    removable: false,
                    clearedValue: defaultTimeRange(miscStore.configs?.chartDefaultDuration),
                    valueProvider: async () => {
                        const {VALUES} = useValues("executions", t)
                        return VALUES.RELATIVE_DATE_OR_ALL_TIME
                    },
                    dateFilterOptions: [
                        {value: "START_DATE", label: t("filter.timeRange.dateFilter.startDate")},
                        {value: "END_DATE", label: t("filter.timeRange.dateFilter.endDate")},
                        {value: "START_OR_END_DATE", label: t("filter.timeRange.dateFilter.startOrEndDate")},
                    ],
                    keyLabelProvider: (meta?: FilterMeta) => {
                        switch (meta?.dateFilter) {
                        case "END_DATE": return t("filter.timeRange.chip.end")
                        case "START_OR_END_DATE": return t("filter.timeRange.chip.startOrEnd")
                        default: return t("filter.timeRange.chip.start")
                        }
                    },
                },
                {
                    key: "labels",
                    label: t("filter.labels_execution.label"),
                    description: t("filter.labels_execution.description"),
                    comparators: [
                        Comparators.IN,
                        Comparators.NOT_IN,
                        Comparators.EQUALS,
                        Comparators.CONTAINS,
                        Comparators.NOT_CONTAINS,
                        Comparators.IS_NOT_NULL,
                        Comparators.IS_NULL,
                    ],
                    comparatorLabels: labelComparatorLabels(t),
                    valueType: "key-value",
                    showComparatorSelection: true,
                },
                {
                    key: "searchableData",
                    label: t("filter.searchableData.label"),
                    description: t("filter.searchableData.description"),
                    comparators: [
                        Comparators.EQUALS,
                        Comparators.NOT_EQUALS,
                        Comparators.IN,
                        Comparators.NOT_IN,
                    ],
                    valueType: "key-value",
                    showComparatorSelection: true,
                },
                {
                    key: "triggerExecutionId",
                    label: t("filter.triggerExecutionId.label"),
                    description: t("filter.triggerExecutionId.description"),
                    comparators: [
                        Comparators.EQUALS,
                        Comparators.NOT_EQUALS,
                        Comparators.CONTAINS,
                        Comparators.STARTS_WITH,
                        Comparators.ENDS_WITH,
                    ],
                    valueType: "text",
                },
                {
                    key: "triggerId",
                    label: t("filter.triggerId.label"),
                    description: t("filter.triggerId.description"),
                    comparators: [
                        Comparators.EQUALS,
                        Comparators.NOT_EQUALS,
                        Comparators.CONTAINS,
                        Comparators.STARTS_WITH,
                        Comparators.ENDS_WITH,
                    ],
                    valueType: "text",
                },
                {
                    key: "parentId",
                    label: t("filter.parentId.label"),
                    description: t("filter.parentId.description"),
                    comparators: [
                        Comparators.EQUALS,
                        Comparators.NOT_EQUALS,
                    ],
                    valueType: "text",
                },
                {
                    key: "taskId",
                    label: t("filter.taskId.label"),
                    description: t("filter.taskId.description"),
                    comparators: [
                        Comparators.EQUALS,
                        Comparators.NOT_EQUALS,
                    ],
                    valueType: "text",
                },
                {
                    // QueryFilter.Field.OPERATION_ID supports EQUALS only, so there is no comparator to offer.
                    key: "operationId",
                    label: t("filter.operationId.label"),
                    description: t("filter.operationId.description"),
                    comparators: [Comparators.EQUALS],
                    valueType: "text",
                },
            ],
        }
    })
}
