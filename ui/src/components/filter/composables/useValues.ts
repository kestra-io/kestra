import {useI18n} from "vue-i18n"
import {computed} from "vue"
import {useMiscStore} from "override/stores/misc"
import {FilterValue} from "@kestra-io/design-system"

import {ALL_TIME_RANGE, State} from "@kestra-io/design-system"
import resource from "../../../models/resource"
import action from "../../../models/action"
import {ExecutionOrigin} from "../../../utils/executionOrigin"

const capitalize = (str: string): string => {
    return str.charAt(0).toUpperCase() + str.slice(1)
}

const buildFromArray = (values: string[], isCapitalized = false): FilterValue[] =>
    values.map((value) => ({
        label: isCapitalized ? capitalize(value) : value,
        value,
    }))

const buildFromObject = (object: object): FilterValue[] =>
    Object.entries(object).map(([key, value]) => ({
        label: key,
        value,
    }))

export function useValues(label: string | undefined, t?: ReturnType<typeof useI18n>["t"]) {
    if (t === undefined) {
        t = useI18n({useScope: "global"}).t
    }

    const isOSS = computed(() => useMiscStore().configs?.edition === "OSS")

    // Override for the scope labels on the dashboard
    const DASHBOARDS = ["dashboard", "custom_dashboard"]
    const SCOPE_LABEL = label === undefined || DASHBOARDS.includes(label) ? t("executions") : label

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

    const RELATIVE_DATE_OR_ALL_TIME = [...RELATIVE_DATE, {label: t("datepicker.allTime"), value: ALL_TIME_RANGE}]

    // Future-direction interval labels — used by filters whose selected date field points to a future
    // event (e.g. the trigger Interval filter when "Apply to" is set to "Next execution date").
    const RELATIVE_DATE_NEXT = [
        {label: t("datepicker.next5minutes"), value: "PT5M"},
        {label: t("datepicker.next15minutes"), value: "PT15M"},
        {label: t("datepicker.next1hour"), value: "PT1H"},
        {label: t("datepicker.next12hours"), value: "PT12H"},
        {label: t("datepicker.next24hours"), value: "PT24H"},
        {label: t("datepicker.next48hours"), value: "PT48H"},
        {label: t("datepicker.next7days"), value: "PT168H"},
        {label: t("datepicker.next30days"), value: "PT720H"},
        {label: t("datepicker.next365days"), value: "PT8760H"},
    ]

    const getRelativeDateLabel = (value: string): string => {
        const found = RELATIVE_DATE.find((item) => item.value === value)
        return found ? found.label : value
    }

    const VALUES = {
        EXECUTION_STATES: buildFromArray(
            State.arrayAllStates().map((state: { name: string }) => state.name),
        ),
        SCOPES: [
            {
                label: t("scope_filter.user", {label: SCOPE_LABEL}),
                description: t("scope_filter.user_description", {label: SCOPE_LABEL}),
                value: "USER",
            },
            {
                label: t("scope_filter.system", {label: SCOPE_LABEL}),
                description: t("scope_filter.system_description", {label: SCOPE_LABEL}),
                value: "SYSTEM",
            },
        ],
        ORIGINS: [
            {
                label: t("filter.origin.manual"),
                description: t("filter.origin.manual_description"),
                value: ExecutionOrigin.MANUAL,
            },
            {
                label: t("filter.origin.triggered"),
                description: t("filter.origin.triggered_description"),
                value: ExecutionOrigin.TRIGGERED,
            },
        ],
        CHILDS: [
            {
                label: t("trigger filter.options.CHILD"),
                description: t("filter.hierarchy.child_description"),
                value: "CHILD",
            },
            {
                label: t("trigger filter.options.MAIN"),
                description: t("filter.hierarchy.parent_description"),
                value: "MAIN",
            },
        ],
        KINDS: [
            {
                label: t("filter.execution_kind.normal"),
                description: t("filter.execution_kind.normal_description"),
                value: "NORMAL",
            },
            {
                label: t("filter.execution_kind.playground"),
                description: t("filter.execution_kind.playground_description"),
                value: "PLAYGROUND",
            },
            {
                label: t("filter.execution_kind.loop"),
                description: t("filter.execution_kind.loop_description"),
                value: "LOOP",
            },
            ...(isOSS.value ? [] : [{
                label: t("filter.execution_kind.test"),
                description: t("filter.execution_kind.test_description"),
                value: "TEST",
            }]),
        ],
        LEVELS: ["TRACE", "DEBUG", "INFO", "WARN", "ERROR"].map(level => ({
            label: level,
            value: level,
            color: `var(--ks-log-${level.toLowerCase()})`,
        })),
        PERMISSIONS: buildFromObject(resource),
        ACTIONS: buildFromObject({
            ...action,
            LOGIN: "LOGIN",
            LOGOUT: "LOGOUT",
        }),
        STATUSES: buildFromArray(["PENDING", "ACCEPTED", "EXPIRED"]),
        AGGREGATIONS: buildFromArray(["SUM", "AVG", "MIN", "MAX"]),
        RELATIVE_DATE,
        RELATIVE_DATE_OR_ALL_TIME,
        RELATIVE_DATE_NEXT,
        TRIGGER_STATES:[
        {label: t("filter.triggerState.enabled"), value: "enabled"},
        {label: t("filter.triggerState.disabled"), value: "disabled"},
    ],
        // Stringified booleans: the filter query serializer calls `toString()` on the value, and the
        // backend parses it back with `Boolean.parseBoolean`.
        TRIGGER_LOCK_STATES: [
            {label: t("filter.triggerLocked.locked"), value: "true"},
            {label: t("filter.triggerLocked.unlocked"), value: "false"},
        ],
        // Mirrors the scheduler's TriggerType enum, exposed by the trigger API as `state.kind`.
        TRIGGER_KINDS: [
            {label: t("filter.triggerKind.schedule"), value: "SCHEDULE"},
            {label: t("filter.triggerKind.polling"), value: "POLLING"},
            {label: t("filter.triggerKind.realtime"), value: "REALTIME"},
        ],
    }

    return {VALUES, getRelativeDateLabel}
}
