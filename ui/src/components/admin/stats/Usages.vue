<template>
    <div v-if="usages" class="usages">
        <div class="header">
            <span>{{ $t("usage") }}</span>
            <div class="actions">
                <KsSelect
                    v-model="period"
                    size="small"
                    class="period"
                    :aria-label="$t('usage period')"
                    data-test="usage-period"
                >
                    <KsOption
                        v-for="option in periodOptions"
                        :key="option.value"
                        :label="option.label"
                        :value="option.value"
                    />
                </KsSelect>
                <slot name="button" />
            </div>
        </div>
        <div class="grid">
            <UsageCard
                :data-value="item.key"
                v-for="item in usageItems"
                :key="item.key"
                :label="$t(item.labelKey)"
                :value="item.value"
                :subtitle="item.subtitle"
                :to="linkFor(item)"
                flat
            />
            <slot name="additional-usages" />
        </div>
    </div>
</template>

<script setup lang="ts">
    import {computed, ref, watch} from "vue"
    import {useRoute, useRouter, type LocationQueryRaw, type RouteLocationRaw, type RouteParamsRaw} from "vue-router"
    import {useI18n} from "vue-i18n"
    import {useMiscStore} from "override/stores/misc"
    import UsageCard from "./UsageCard.vue"
    import {START_QUERY_KEY} from "../../../composables/useTimelineRange"
    import {dateUtils, dayjs, KsOption, KsSelect} from "@kestra-io/design-system"
    import type {MiscControllerApiUsage, DailyExecutionStatistics} from "@kestra-io/kestra-sdk"

    type UsagePeriod = 1 | 7 | 30

    /** Usage statistics leave out the Getting Started flows, so the Flows list they link to does too. */
    const WITHOUT_TUTORIAL_FLOWS: LocationQueryRaw = {"filters[namespace][NOT_IN]": "tutorial"}

    type UsageFlows = NonNullable<MiscControllerApiUsage["flows"]> & {namespacesTreeCount?: number}

    interface UsageItem {
        key: string;
        labelKey: string;
        value: number;
        subtitle?: string;
        route: string;
        params?: RouteParamsRaw;
        query?: LocationQueryRaw;
        linked?: boolean;
    }

    const props = defineProps<{
        fetchedUsages?: MiscControllerApiUsage;
    }>()

    const emit = defineEmits<{
        (e: "loaded"): void;
    }>()

    const period = defineModel<UsagePeriod>("period", {default: 1})

    const router = useRouter()
    const route = useRoute()
    const miscStore = useMiscStore()
    const {t} = useI18n()

    const usages = ref<MiscControllerApiUsage>()

    const periodOptions = computed(() => [
        {value: 1 as UsagePeriod, label: t("datepicker.24hours")},
        {value: 7 as UsagePeriod, label: t("datepicker.7days")},
        {value: 30 as UsagePeriod, label: t("datepicker.30days")},
    ])

    const isInstance = computed(() => route.params.type === "instance")

    const flowUsage = computed(() => usages.value?.flows as UsageFlows | undefined)
    const namespaces = computed(() => flowUsage.value?.namespacesTreeCount ?? flowUsage.value?.namespacesCount ?? 0)
    const namespacesHint = computed(() =>
        flowUsage.value?.namespacesTreeCount === undefined ? undefined : t("usage hint namespaces"),
    )
    const flows = computed(() => usages.value?.flows?.count ?? 0)
    const tasks = computed(() => sumValues(usages.value?.flows?.taskTypeCount))
    const taskRunners = computed(() => sumValues(usages.value?.flows?.taskRunnerTypeCount))
    const triggers = computed(() => sumValues(usages.value?.flows?.triggerTypeCount))

    const namespaceRoute = computed(() => {
        try {
            router.resolve({name: "namespaces/list"})
            return "namespaces/list"
        } catch {
            return "flows/list"
        }
    })

    const dailyExecutions = computed<DailyExecutionStatistics[]>(() =>
        (usages.value?.executions?.dailyExecutionsCount ?? []).filter((entry) => entry.groupBy === "day"),
    )

    const windowStart = computed(() => dayjs.utc().subtract(period.value, "day"))

    // When the first day with any execution comes noticeably after the window start, the instance
    // (or tenant) is younger than the window, so the figures only cover what exists since then.
    const dataStart = computed(() => {
        const firstDay = dailyExecutions.value
            .filter((day) => (day.duration.count ?? 0) > 0 && day.startDate)
            .map((day) => dayjs.utc(day.startDate).startOf("day"))
            .sort((a, b) => a.valueOf() - b.valueOf())[0]

        return firstDay && firstDay.diff(windowStart.value, "day") > 1 ? firstDay : undefined
    })

    const executionsQuery = computed<LocationQueryRaw>(() => ({
        [START_QUERY_KEY]: (dataStart.value ?? windowStart.value).toISOString(),
    }))

    const subtitle = computed(() => dataStart.value
        ? t("since {date}", {date: dateUtils.dateFilter(dataStart.value.toDate(), "D MMM")})
        : undefined,
    )

    const executionCount = computed(() =>
        dailyExecutions.value.reduce((total, day) => total + (day.duration.count ?? 0), 0),
    )

    const executionDurationMinutes = computed(() => {
        const total = dailyExecutions.value.reduce(
            (acc, day) => acc.add(dayjs.duration(day.duration.sum ?? "PT0S")),
            dayjs.duration("PT0S"),
        )
        return Math.floor(total.asMinutes())
    })

    const taskRunCount = computed(() =>
        dailyExecutions.value.reduce((total, day) => total + (day.taskRunsDuration?.count ?? 0), 0),
    )

    const taskRunDurationMinutes = computed(() => {
        const total = dailyExecutions.value.reduce(
            (acc, day) => acc.add(dayjs.duration(day.taskRunsDuration?.sum ?? "PT0S")),
            dayjs.duration("PT0S"),
        )
        return Math.floor(total.asMinutes())
    })

    const usageItems = computed<UsageItem[]>(() => [
        {
            key: "namespaces",
            labelKey: "namespaces",
            value: namespaces.value,
            subtitle: namespacesHint.value,
            route: namespaceRoute.value,
        },
        {
            key: "flows",
            labelKey: "flows",
            value: flows.value,
            subtitle: t("usage hint flows"),
            route: "flows/list",
            query: WITHOUT_TUTORIAL_FLOWS,
        },
        {
            key: "tasks",
            labelKey: "usage tasks",
            value: tasks.value,
            subtitle: t("usage hint tasks"),
            route: "flows/list",
            query: WITHOUT_TUTORIAL_FLOWS,
        },
        {
            key: "taskRunners",
            labelKey: "usage task runners",
            value: taskRunners.value,
            subtitle: t("usage hint task runners"),
            route: "flows/list",
            query: WITHOUT_TUTORIAL_FLOWS,
        },
        {
            key: "triggers",
            labelKey: "triggers",
            value: triggers.value,
            subtitle: t("usage hint triggers"),
            route: "admin/triggers",
            params: {tab: "manage"},
        },
        {
            key: "executions",
            labelKey: "executions",
            value: executionCount.value,
            subtitle: subtitle.value,
            route: "executions/list",
            query: executionsQuery.value,
        },
        {
            key: "executionsDuration",
            labelKey: "executions duration (in minutes)",
            value: executionDurationMinutes.value,
            subtitle: subtitle.value,
            route: "executions/list",
            linked: false,
        },
        {
            key: "taskRuns",
            labelKey: "task runs",
            value: taskRunCount.value,
            subtitle: subtitle.value,
            route: "executions/list",
            query: executionsQuery.value,
        },
        {
            key: "taskRunsDuration",
            labelKey: "task runs duration (in minutes)",
            value: taskRunDurationMinutes.value,
            subtitle: subtitle.value,
            route: "executions/list",
            linked: false,
        },
    ])

    function sumValues(record?: Record<string, number>): number {
        return Object.values(record ?? {}).reduce((total, value) => total + value, 0)
    }

    function linkFor(item: UsageItem): RouteLocationRaw | undefined {
        if (isInstance.value || item.linked === false) {
            return undefined
        }
        return {name: item.route, params: item.params, query: item.query}
    }

    watch(
        () => props.fetchedUsages,
        async (next) => {
            usages.value = next ?? await miscStore.loadAllUsages(period.value)
            emit("loaded")
        },
        {immediate: true},
    )

    // Without usages handed in, this component loads them itself, so it also reloads them for the new window.
    watch(period, async (next) => {
        if (props.fetchedUsages === undefined) {
            const loaded = await miscStore.loadAllUsages(next)
            // A slower response for a window the user already left must not land under the current label.
            if (period.value === next) {
                usages.value = loaded
            }
        }
    })
</script>

<style scoped>
    .usages {
        padding: var(--ks-spacing-5) var(--ks-spacing-5) var(--ks-spacing-2);
        border: 1px solid var(--ks-border-default);
        border-radius: var(--ks-radius-base);
        background: var(--ks-bg-surface);
        container-type: inline-size;

        .header {
            display: flex;
            align-items: center;
            justify-content: space-between;
            width: 100%;
            margin-bottom: var(--ks-spacing-2);

            > span {
                font-size: var(--ks-font-size-md);
                font-weight: var(--ks-font-weight-bold);
                color: var(--ks-text-primary);
            }

            .actions {
                display: flex;
                align-items: center;
                gap: var(--ks-spacing-2);
            }

            .period {
                width: 120px;
            }
        }

        .grid {
            display: grid;
            grid-template-columns: repeat(2, minmax(0, 1fr));
            column-gap: var(--ks-spacing-5);

            @container (min-width: 36rem) {
                grid-template-columns: repeat(4, minmax(0, 1fr));
            }

            @container (min-width: 60rem) {
                grid-template-columns: repeat(6, minmax(0, 1fr));
            }
        }
    }
</style>
