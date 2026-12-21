import {Comparators, type FilterKeyConfig} from "@kestra-io/design-system"
import type {useI18n} from "vue-i18n"
import {useValues} from "../composables/useValues"
import {ORIGIN_FILTER_KEY} from "../../../utils/executionOrigin"

export const originFilterKey = (t: ReturnType<typeof useI18n>["t"]): FilterKeyConfig => ({
    key: ORIGIN_FILTER_KEY,
    label: t("filter.origin.label"),
    description: t("filter.origin.description"),
    comparators: [Comparators.IN, Comparators.NOT_IN],
    valueType: "multi-select",
    valueProvider: async () => useValues("executions", t).VALUES.ORIGINS,
    staticOptions: true,
    showComparatorSelection: true,
})
