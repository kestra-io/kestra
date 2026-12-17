<template>
    <div class="executions-timeline" :class="{expanded}" :style="{'--timeline-row-label-width': `${ROW_LABEL_WIDTH_PX}px`}">
        <TimelineToolbar
            :rangeStartMs="rangeStartMs"
            :rangeEndMs="rangeEndMs"
            :expanded="expanded"
            :density="density.points"
            :densityGranularityMs="density.granularityMs"
            :densityIgnoredFilters="densityIgnoredFilterLabels"
            :densityLoadFailed="densityLoadFailed"
            :scrubberWidthPx="availableWidthPx"
            @custom-range="({startMs, endMs}) => setRange(startMs, endMs)"
            @zoom="zoom"
            @pan="pan"
            @now="goToNow"
            @update:expanded="expanded = $event"
        />

        <div v-if="showBreadcrumb" class="timeline-breadcrumb-bar">
            <KsBreadcrumb :items="breadcrumbItems" />
            <div class="scope-stats">
                <KsTag>{{ $t("executionsTimeline.breadcrumb.total", {count: scopedTotal}) }}</KsTag>
                <KsTag v-if="scopedFailedCount > 0" type="danger" data-test="timeline-failed-count">
                    {{ $t("executionsTimeline.breadcrumb.failed", {count: scopedFailedCount}) }}
                </KsTag>
            </div>
        </div>

        <KsAlert
            v-if="isTruncated"
            type="warning"
            data-test="timeline-truncated"
            :description="$t('executionsTimeline.truncated.description', {shown: rawExecutions.length, total: fetchedTotal})"
            :closable="false"
        />

        <div ref="bodyRef" class="timeline-body">
            <KsSkeleton :loading="loading" :rows="5" animated>
                <template #template>
                    <div class="timeline-skeleton">
                        <div v-for="i in 5" :key="i" class="skel-row">
                            <KsSkeleton :rows="1" animated style="width: var(--timeline-row-label-width)" />
                            <KsSkeleton :rows="1" animated style="flex: 1" />
                        </div>
                    </div>
                </template>

                <KsAlert data-test="executions-timeline-error-title-alert" v-if="error" type="error" :title="$t('executionsTimeline.error.title')" :description="error" :closable="false" />

                <template v-else-if="rows.length === 0">
                    <KsNoData :description="$t('executionsTimeline.empty.description')" />
                    <div class="empty-actions">
                        <KsButton data-test="executions-timeline-reset-filters" @click="emit('reset-filters')">
                            {{ $t("executionsTimeline.empty.resetFilters") }}
                        </KsButton>
                        <KsButton data-test="executions-timeline-apply-preset" type="primary" @click="applyPreset('PT168H')">
                            {{ $t("executionsTimeline.empty.widenRange") }}
                        </KsButton>
                    </div>
                </template>

                <template v-else>
                    <div class="timeline-axis">
                        <span v-for="tick in axisTicks" :key="tick.key" class="timeline-axis-tick">{{ tick.label }}</span>
                        <span v-if="nowPercent !== undefined" class="timeline-axis-now" :style="{left: `${nowPercent}%`}">
                            {{ $t("now") }}
                        </span>
                    </div>

                    <TransitionGroup name="timeline-row" tag="div" class="timeline-rows">
                        <TimelineRow
                            v-for="row in rows"
                            :key="row.key"
                            :label="row.label"
                            :executions="row.executions"
                            :densityPoints="row.densityPoints"
                            :densityGranularityMs="aggregation?.granularityMs"
                            :total="row.total"
                            :failed="row.failed"
                            :rangeStartMs="rangeStartMs"
                            :rangeEndMs="rangeEndMs"
                            :availableWidthPx="availableWidthPx"
                            :packLanes="viewLevel === 'flow'"
                            :dimmedStates="dimmedStates"
                            :drillable="viewLevel !== 'flow'"
                            @drill-in="onDrillIn(row)"
                            @open-own-page="onOpenOwnPage(row)"
                            @show-only-flow="onShowOnlyFlow"
                            @zoom-to-range="({startMs, endMs}) => setRange(startMs, endMs)"
                        />
                    </TransitionGroup>
                </template>
            </KsSkeleton>
        </div>

        <div v-if="legendItems.length > 0" class="timeline-legend">
            <ChartLegend
                :items="legendItems"
                :formatValue="(v: number) => String(v)"
                :toggledOff="dimmedStates"
                @toggle="onLegendToggle"
            />
        </div>
    </div>
</template>

<script setup lang="ts">
    import {computed, onMounted, onUnmounted, ref, watch} from "vue"
    import {useI18n} from "vue-i18n"
    import {useRoute, useRouter} from "vue-router"
    import {dateUtils, type FilterConfiguration, type KsBreadcrumbItem} from "@kestra-io/design-system"
    import type {ApiLightExecution, PagedResultsApiLightExecution} from "@kestra-io/kestra-sdk"

    import TimelineToolbar from "./TimelineToolbar.vue"
    import TimelineRow from "./TimelineRow.vue"
    import ChartLegend from "../../dashboard/sections/ChartLegend.vue"
    import {useExecutionsStore} from "../../../stores/executions"
    import {useExecutionsQueryScope} from "../../../composables/useExecutionsQueryScope"
    import {useTimelineRange, computeScrubberDomain, START_QUERY_KEY, END_QUERY_KEY, TIME_RANGE_QUERY_KEY} from "../../../composables/useTimelineRange"
    import {useExecutionsDensity, type ExecutionsDensity, type ExecutionsRowDensity} from "../../../composables/useExecutionsDensity"
    import {useExecutionFilter} from "../../filter/configurations/executionFilter"
    import {useFlowExecutionFilter} from "../../filter/configurations/flowExecutionFilter"
    import {
        groupByNamespace, groupDensityByNamespace, countByState, countPointsByState, buildAxisTicks, axisTickCount, axisTickFormat,
        isFailedLikeState, isWithinNamespace, resolveFetchMode, stateChartColor, MAX_RAW_EXECUTIONS,
        type DensityPoint, type FetchMode, type RowDensityPoint, type StateCount, type TimelineExecution,
    } from "../../../utils/executionsTimeline"
    import {latestRequest} from "../../../utils/latestRequest"

    const STATE_EXCLUDE_KEY = "filters[state][NOT_IN]"
    const TIME_FILTER_KEYS = [TIME_RANGE_QUERY_KEY, START_QUERY_KEY, END_QUERY_KEY]
    const ROW_LABEL_WIDTH_PX = 180
    const ROUTE_SETTLE_TIMEOUT_MS = 2000

    const props = withDefaults(defineProps<{
        namespace?: string;
        flowId?: string;
        statuses?: string[];
        labels?: Record<string, string>;
        childFilter?: "MAIN" | "CHILD";
    }>(), {
        namespace: undefined,
        flowId: undefined,
        statuses: () => [],
        labels: undefined,
        childFilter: undefined,
    })

    const emit = defineEmits<{
        "reset-filters": [];
    }>()

    const {t} = useI18n()
    const route = useRoute()
    const router = useRouter()
    const executionsStore = useExecutionsStore()

    const executionFilter = useExecutionFilter()
    const flowExecutionFilter = useFlowExecutionFilter()

    const drillNamespace = defineModel<string | undefined>("drillNamespace", {default: undefined})
    const drillFlowId = defineModel<string | undefined>("drillFlowId", {default: undefined})

    const effectiveNamespace = computed(() => drillNamespace.value ?? props.namespace)
    const effectiveFlowId = computed(() => props.flowId ?? drillFlowId.value)

    const viewLevel = computed<"all" | "namespace" | "flow">(() => {
        if (effectiveFlowId.value) return "flow"
        if (effectiveNamespace.value) return "namespace"
        return "all"
    })

    const activeFilterConfiguration = computed<FilterConfiguration>(() =>
        (props.namespace === undefined || props.flowId === undefined) ? executionFilter.value : flowExecutionFilter.value,
    )
    const {loadQuery} = useExecutionsQueryScope(activeFilterConfiguration, computed(() => ({
        namespace: effectiveNamespace.value,
        flowId: effectiveFlowId.value,
        statuses: props.statuses,
        labels: props.labels,
        childFilter: props.childFilter,
    })))

    const {rangeStartMs, rangeEndMs, setRange, applyPreset, zoom, pan, goToNow, refreshNow} = useTimelineRange()

    const expanded = defineModel<boolean>("expanded", {default: false})
    const loading = ref(false)
    const error = ref<string | undefined>(undefined)
    const rawExecutions = ref<TimelineExecution[]>([])
    const bodyRef = ref<HTMLElement | null>(null)
    const availableWidthPx = ref(600)

    const dimmedStates = computed<Set<string>>(() => {
        const raw = route.query[STATE_EXCLUDE_KEY]
        const value = Array.isArray(raw) ? raw[0] : raw
        return new Set((value ?? "").split(",").filter(Boolean))
    })

    const showBreadcrumb = computed(() => props.flowId === undefined)

    const aggregation = ref<{rowPoints: RowDensityPoint[]; granularityMs: number} | undefined>(undefined)
    const fetchMode = ref<FetchMode>("raw")

    const scopedExecutions = computed(() => rawExecutions.value)
    const visibleRowPoints = computed(() => (aggregation.value?.rowPoints ?? []).filter(point => !dimmedStates.value.has(point.state)))
    const aggregatedGroups = computed(() => groupDensityByNamespace(visibleRowPoints.value))
    const scopedTotal = computed(() => aggregation.value
        ? aggregatedGroups.value.reduce((sum, group) => sum + group.total, 0)
        : scopedExecutions.value.length,
    )
    const scopedFailedCount = computed(() => aggregation.value
        ? aggregatedGroups.value.reduce((sum, group) => sum + group.failed, 0)
        : scopedExecutions.value.filter(e => isFailedLikeState(e.state)).length,
    )

    interface TimelineRowData {
        key: string;
        label: string;
        executions: TimelineExecution[];
        densityPoints?: DensityPoint[];
        total: number;
        failed: number;
        namespace: string;
        flowId?: string;
    }

    const rows = computed<TimelineRowData[]>(() => {
        if (aggregation.value) return aggregatedRows.value

        if (viewLevel.value === "flow") {
            return [{
                key: effectiveFlowId.value!,
                label: effectiveFlowId.value!,
                executions: scopedExecutions.value,
                total: scopedExecutions.value.length,
                failed: scopedFailedCount.value,
                namespace: effectiveNamespace.value!,
                flowId: effectiveFlowId.value,
            }]
        }

        if (viewLevel.value === "namespace") {
            const namespace = effectiveNamespace.value!
            return groupByNamespace(scopedExecutions.value)
                .filter(group => isWithinNamespace(group.namespace, namespace))
                .flatMap(group => group.flows)
                .map(flow => ({
                    key: `${flow.namespace}.${flow.flowId}`,
                    label: flow.namespace === namespace ? flow.flowId : `${flow.namespace.slice(namespace.length + 1)}.${flow.flowId}`,
                    executions: flow.executions,
                    total: flow.total,
                    failed: flow.failed,
                    namespace: flow.namespace,
                    flowId: flow.flowId,
                }))
        }

        return groupByNamespace(scopedExecutions.value).map(group => ({
            key: group.namespace,
            label: group.namespace,
            executions: group.flows.flatMap(f => f.executions),
            total: group.total,
            failed: group.failed,
            namespace: group.namespace,
        }))
    })

    const aggregatedRows = computed<TimelineRowData[]>(() => {
        if (viewLevel.value === "flow") {
            return [{
                key: effectiveFlowId.value!,
                label: effectiveFlowId.value!,
                executions: [],
                densityPoints: aggregatedGroups.value.flatMap(group => group.flows.flatMap(flow => flow.points)),
                total: scopedTotal.value,
                failed: scopedFailedCount.value,
                namespace: effectiveNamespace.value!,
                flowId: effectiveFlowId.value,
            }]
        }

        if (viewLevel.value === "namespace") {
            const namespace = effectiveNamespace.value!
            return aggregatedGroups.value
                .filter(group => isWithinNamespace(group.namespace, namespace))
                .flatMap(group => group.flows)
                .map(flow => ({
                    key: `${flow.namespace}.${flow.flowId}`,
                    label: flow.namespace === namespace ? flow.flowId : `${flow.namespace.slice(namespace.length + 1)}.${flow.flowId}`,
                    executions: [],
                    densityPoints: flow.points,
                    total: flow.total,
                    failed: flow.failed,
                    namespace: flow.namespace,
                    flowId: flow.flowId,
                }))
        }

        return aggregatedGroups.value.map(group => ({
            key: group.namespace,
            label: group.namespace,
            executions: [],
            densityPoints: group.flows.flatMap(flow => flow.points),
            total: group.total,
            failed: group.failed,
            namespace: group.namespace,
        }))
    })

    const rawLegendCounts = ref<StateCount[]>([])
    const legendCounts = computed(() => aggregation.value ? countPointsByState(aggregation.value.rowPoints) : rawLegendCounts.value)
    const legendItems = computed(() =>
        legendCounts.value.map(({state, count}) => ({
            label: state,
            color: stateChartColor(state),
            count,
        })),
    )

    const isPinnedToNow = computed(() => Date.now() - rangeEndMs.value < 60_000)

    const nowPercent = computed(() => {
        const now = Date.now()
        const span = rangeEndMs.value - rangeStartMs.value
        if (isPinnedToNow.value || span <= 0 || now < rangeStartMs.value || now > rangeEndMs.value) return undefined
        return ((now - rangeStartMs.value) / span) * 100
    })

    const axisTicks = computed(() => {
        const tickCount = axisTickCount(availableWidthPx.value)
        const format = axisTickFormat(rangeEndMs.value - rangeStartMs.value, tickCount)
        return buildAxisTicks(rangeStartMs.value, rangeEndMs.value, tickCount, Date.now()).map((tick, i) => ({
            key: `${i}-${tick.ms}`,
            label: tick.isNow ? t("now") : dateUtils.dateFilter(new Date(tick.ms).toISOString(), format),
        }))
    })

    const breadcrumbItems = computed<KsBreadcrumbItem[]>(() => {
        const items: KsBreadcrumbItem[] = []
        const isDrilled = drillNamespace.value !== undefined || drillFlowId.value !== undefined
        items.push({
            label: props.namespace ?? t("executionsTimeline.breadcrumb.all"),
            onClick: resetToAll,
            disabled: !isDrilled,
        })
        if (drillNamespace.value && drillNamespace.value !== props.namespace) {
            items.push({
                label: drillNamespace.value,
                onClick: resetToNamespace,
                disabled: viewLevel.value === "namespace",
            })
        }
        if (effectiveFlowId.value) {
            items.push({label: effectiveFlowId.value, disabled: true})
        }
        return items
    })

    function resetToAll() {
        drillNamespace.value = undefined
        drillFlowId.value = undefined
    }

    function resetToNamespace() {
        drillFlowId.value = undefined
    }

    function onDrillIn(row: TimelineRowData) {
        if (viewLevel.value === "flow") return
        drillNamespace.value = row.namespace
        if (viewLevel.value === "namespace" && row.flowId) {
            drillFlowId.value = row.flowId
        }
    }

    function onOpenOwnPage(row: TimelineRowData) {
        if (row.flowId) {
            router.push({name: "flows/update", params: {namespace: row.namespace, id: row.flowId}})
        } else {
            router.push({name: "namespaces/update", params: {id: row.namespace}})
        }
    }

    function onShowOnlyFlow({namespace, flowId}: {namespace: string; flowId: string}) {
        drillNamespace.value = namespace
        drillFlowId.value = flowId
    }

    function onLegendToggle(state: string) {
        const next = new Set(dimmedStates.value)
        if (next.has(state)) next.delete(state)
        else next.add(state)

        const {[STATE_EXCLUDE_KEY]: _current, ...rest} = route.query
        router.push({
            query: next.size > 0 ? {...rest, [STATE_EXCLUDE_KEY]: [...next].join(",")} : rest,
        })
    }

    const {fetchDensity, fetchRowDensity} = useExecutionsDensity()
    const EMPTY_DENSITY: ExecutionsDensity = {points: [], granularityMs: 60_000, ignoredFilters: []}
    const density = ref<ExecutionsDensity>(EMPTY_DENSITY)
    const densityLoadFailed = ref(false)
    const densityIgnoredFilterLabels = computed(() => density.value.ignoredFilters.map(field =>
        field === "q" ? t("search") : activeFilterConfiguration.value.keys?.find(key => key.key === field)?.label ?? field,
    ))

    const fetchedTotal = ref(0)
    const isTruncated = computed(() => !aggregation.value && fetchedTotal.value > rawExecutions.value.length)

    function mapToTimelineExecutions(results: ApiLightExecution[] | undefined): TimelineExecution[] {
        return (results ?? [])
            .filter((execution): execution is ApiLightExecution & {state: {startDate: string}} => Boolean(execution.state?.startDate))
            .map((execution) => ({
                id: execution.id,
                namespace: execution.namespace,
                flowId: execution.flowId,
                state: execution.state.current,
                startMs: new Date(execution.state.startDate).getTime(),
                endMs: execution.state.endDate ? new Date(execution.state.endDate).getTime() : Date.now(),
                ongoing: !execution.state.endDate,
            }))
    }

    async function fetchDensitySafely(...args: Parameters<typeof fetchDensity>): Promise<ExecutionsDensity | undefined> {
        try {
            return await fetchDensity(...args)
        } catch (densityError) {
            console.error("Failed to load timeline density", densityError)
            return undefined
        }
    }

    async function fetchRowDensitySafely(...args: Parameters<typeof fetchRowDensity>): Promise<ExecutionsRowDensity | undefined> {
        try {
            return await fetchRowDensity(...args)
        } catch (rowsError) {
            console.error("Failed to load timeline aggregated rows", rowsError)
            return undefined
        }
    }

    function drawableAggregation(rows: ExecutionsRowDensity | undefined): ExecutionsRowDensity | undefined {
        return rows && !rows.isCapped && rows.ignoredFilters.length === 0 ? rows : undefined
    }

    const AGGREGATION_CACHE_TTL_MS = 30_000

    let cachedAggregation: {key: string; rows: ExecutionsRowDensity; fetchedAtMs: number} | undefined

    const startFetch = latestRequest()

    async function fetchExecutions() {
        const isLatest = startFetch()
        const isStale = () => !isLatest()
        loading.value = true
        error.value = undefined
        try {
            const query = loadQuery({
                size: MAX_RAW_EXECUTIONS,
                page: 1,
                sort: "state.startDate:desc",
                commit: false,
            })
            const visibleStartMs = rangeStartMs.value
            const visibleEndMs = rangeEndMs.value
            const [domainStartMs, domainEndMs] = computeScrubberDomain(visibleStartMs, visibleEndMs)
            const [response, fetchedDensity] = await Promise.all([
                executionsStore.findExecutions(query) as Promise<PagedResultsApiLightExecution>,
                fetchDensitySafely(query, domainStartMs, domainEndMs),
            ])
            if (isStale()) return

            const fetched = mapToTimelineExecutions(response.results)
            const total = response.total ?? response.results?.length ?? 0

            let aggregated: ExecutionsRowDensity | undefined
            if (resolveFetchMode(total, fetchMode.value) === "aggregated") {
                const {[STATE_EXCLUDE_KEY]: _excluded, ...rowsQuery} = query
                const aggregationKey = JSON.stringify({rowsQuery, visibleStartMs, visibleEndMs})
                const isCacheFresh = cachedAggregation?.key === aggregationKey
                    && Date.now() - cachedAggregation.fetchedAtMs < AGGREGATION_CACHE_TTL_MS
                if (!isCacheFresh) {
                    const fetchedAtMs = Date.now()
                    const rows = await fetchRowDensitySafely(rowsQuery, visibleStartMs, visibleEndMs, fetchedAtMs, isStale)
                    if (isStale()) return
                    cachedAggregation = rows ? {key: aggregationKey, rows, fetchedAtMs} : undefined
                }
                aggregated = drawableAggregation(cachedAggregation?.rows)
            }

            let legend: StateCount[] = []
            if (!aggregated) {
                const {[STATE_EXCLUDE_KEY]: _excluded, ...legendQuery} = query
                const legendExecutions = dimmedStates.value.size > 0
                    ? mapToTimelineExecutions(((await executionsStore.findExecutions(legendQuery)) as PagedResultsApiLightExecution).results)
                    : fetched
                if (isStale()) return
                legend = countByState(legendExecutions)
            }

            rawExecutions.value = fetched
            fetchedTotal.value = total
            fetchMode.value = aggregated ? "aggregated" : "raw"
            aggregation.value = aggregated && {rowPoints: aggregated.rowPoints, granularityMs: aggregated.granularityMs}
            density.value = fetchedDensity ?? EMPTY_DENSITY
            densityLoadFailed.value = fetchedDensity === undefined
            rawLegendCounts.value = legend
        } catch (fetchError) {
            if (isStale()) return
            console.error("Failed to load timeline executions", fetchError)
            error.value = t("executionsTimeline.error.description")
        } finally {
            if (!isStale()) loading.value = false
        }
    }

    const fetchKey = computed(() => {
        const {page: _page, size: _size, sort: _sort, ...filters} = route.query
        return JSON.stringify({
            query: filters,
            namespace: effectiveNamespace.value,
            flowId: effectiveFlowId.value,
            rangeStartMs: rangeStartMs.value,
            rangeEndMs: rangeEndMs.value,
        })
    })

    const hasTimeFilter = computed(() => TIME_FILTER_KEYS.some(key => route.query[key] !== undefined))
    const settleTimedOut = ref(false)
    const isRouteSettled = computed(() => hasTimeFilter.value || settleTimedOut.value)
    const settleTimer = setTimeout(() => settleTimedOut.value = true, ROUTE_SETTLE_TIMEOUT_MS)

    watch([fetchKey, isRouteSettled], () => {
        if (isRouteSettled.value) fetchExecutions()
    }, {immediate: true})

    function reload() {
        const previousKey = fetchKey.value
        cachedAggregation = undefined
        refreshNow()
        if (fetchKey.value === previousKey) fetchExecutions()
    }

    defineExpose({reload})

    let resizeObserver: ResizeObserver | undefined

    onMounted(() => {
        if (bodyRef.value && typeof ResizeObserver !== "undefined") {
            resizeObserver = new ResizeObserver(entries => {
                const entry = entries[0]
                if (entry) availableWidthPx.value = Math.max(entry.contentRect.width - ROW_LABEL_WIDTH_PX, 100)
            })
            resizeObserver.observe(bodyRef.value)
        }
    })

    onUnmounted(() => {
        clearTimeout(settleTimer)
        resizeObserver?.disconnect()
    })
</script>

<style scoped>
.executions-timeline {
    display: flex;
    flex-direction: column;
    border: 1px solid var(--ks-border-default);
    border-radius: var(--ks-radius-base);
    background: var(--ks-bg-surface);
    box-shadow: 0 var(--ks-spacing-1) var(--ks-spacing-2) 0 var(--ks-shadow-element);
    overflow: hidden;
    margin-bottom: var(--ks-spacing-4);
    transition: border-color var(--ks-duration-slow) ease, border-radius var(--ks-duration-slow) ease,
        box-shadow var(--ks-duration-slow) ease, margin-bottom var(--ks-duration-slow) ease;
}

.executions-timeline.expanded {
    border-color: transparent;
    border-radius: 0;
    box-shadow: 0 var(--ks-spacing-1) var(--ks-spacing-2) 0 transparent;
    margin-bottom: 0;
}

@media (prefers-reduced-motion: reduce) {
    .executions-timeline {
        transition: none;
    }
}

.timeline-breadcrumb-bar {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--ks-spacing-3);
    padding: var(--ks-spacing-2) var(--ks-spacing-4);
    border-bottom: 1px solid var(--ks-border-default);
}

.scope-stats {
    display: flex;
    gap: var(--ks-spacing-2);
    font-variant-numeric: tabular-nums;
}

.timeline-body {
    padding: var(--ks-spacing-3) var(--ks-spacing-4);
    max-height: 18.75rem;
    overflow-y: auto;
}

.executions-timeline.expanded .timeline-body {
    max-height: none;
    min-height: 70vh;
}

.timeline-axis {
    position: relative;
    display: flex;
    margin-left: var(--timeline-row-label-width);
    padding-bottom: var(--ks-spacing-2);
    margin-bottom: var(--ks-spacing-2);
    border-bottom: 1px dashed var(--ks-border-default);
}

.timeline-axis-tick {
    flex: 1;
    font-size: var(--ks-font-size-2xs);
    color: var(--ks-text-muted);
    text-align: left;
    font-variant-numeric: tabular-nums;

    &:last-child {
        flex: 0;
        text-align: right;
        white-space: nowrap;
    }
}

.timeline-axis-now {
    position: absolute;
    bottom: 100%;
    transform: translateX(-50%);
    font-size: var(--ks-font-size-2xs);
    font-weight: 700;
    color: var(--ks-bg-surface);
    background: var(--ks-text-primary);
    border-radius: var(--ks-radius-xs);
    padding: 0 var(--ks-spacing-1);
    white-space: nowrap;
}

.timeline-row-enter-active {
    transition: opacity var(--ks-duration-base) ease;
}

.timeline-row-leave-active {
    transition: opacity var(--ks-duration-fast) ease;
}

.timeline-row-enter-from,
.timeline-row-leave-to {
    opacity: 0;
}

@media (prefers-reduced-motion: reduce) {
    .timeline-row-enter-active,
    .timeline-row-leave-active {
        transition: none;
    }
}

.timeline-skeleton {
    display: flex;
    flex-direction: column;
    gap: var(--ks-spacing-3);
}

.skel-row {
    display: flex;
    align-items: center;
    gap: var(--ks-spacing-3);
    min-height: calc(1.75rem + var(--ks-spacing-2) * 2);
}

.empty-actions {
    display: flex;
    justify-content: center;
    gap: var(--ks-spacing-2);
    margin-top: var(--ks-spacing-2);
}

.timeline-legend {
    padding: var(--ks-spacing-3) var(--ks-spacing-4);
}
</style>
