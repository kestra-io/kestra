<template>
    <div class="dashboard-sections-container">
        <section id="charts" :class="{padding}">
            <div
                v-for="chart in props.charts"
                :key="`chart__${chart.id}`"
                data-test="dashboard-chart"
                :data-value="chart.id"
                class="dashboard-block"
                :class="{
                    [`dash-width-${chart.chartOptions?.width || 6}`]: true
                }"
            >
                <div :class="{'is-kpi': isKPIChart(chart.type)}">
                    <div class="chart-header">
                        <div id="charts_heading">
                            <p v-if="!isKPIChart(chart.type)">
                                <span class="chart-title-line">
                                    <KsIcon
                                        v-if="titleWarning(chart.id)"
                                        class="chart-title-warning"
                                        color="var(--ks-icon-warning)"
                                        data-test="chart-title-warning"
                                        :tooltip="titleWarning(chart.id)"
                                        :aria-label="titleWarning(chart.id)"
                                    >
                                        <AlertOutline />
                                    </KsIcon>
                                    <span class="chart-title">
                                        {{ labels(chart).title }}
                                    </span>
                                    <small v-if="notices[chart.id]?.metadata" class="chart-metadata">
                                        <i18n-t keypath="dashboards.dataFrom" scope="global" tag="span">
                                            <template #date>
                                                <KsDateAgo :date="notices[chart.id]?.metadata?.date" />
                                            </template>
                                        </i18n-t>
                                    </small>
                                </span>
                                <template v-if="labels(chart)?.description">
                                    <br>
                                    <small>
                                        {{ labels(chart).description }}
                                    </small>
                                </template>
                            </p>
                        </div>
                        <div id="charts_buttons">
                            <KsTooltip
                                v-if="isExportableChart(chart.type) && isPaginationEnabled(chart)"
                                :content="$t('dashboards.exportTo.csv')"
                            >
                                <KsDropdown data-test="sections-export-chart-dropdown" trigger="click">
                                    <KsButton
                                        data-test="sections-export-chart"
                                        :icon="Download"
                                        :aria-label="$t('dashboards.exportTo.csv')"
                                        link
                                        class="chart-action"
                                    />
                                    <template #dropdown>
                                        <KsDropdownMenu>
                                            <KsDropdownItem data-test="sections-export-current-page" @click="exportChart(chart)">
                                                {{ $t("dashboards.exportTo.currentPage") }}
                                            </KsDropdownItem>
                                            <KsDropdownItem data-test="sections-export-all-rows" @click="exportChart(chart, true)">
                                                {{ $t("dashboards.exportTo.allRows") }}
                                            </KsDropdownItem>
                                        </KsDropdownMenu>
                                    </template>
                                </KsDropdown>
                            </KsTooltip>

                            <KsButton
                                data-test="sections-export-chart"
                                v-else-if="isExportableChart(chart.type)"
                                :icon="Download"
                                :tooltip="$t('dashboards.exportTo.csv')"
                                link
                                class="chart-action"
                                @click="exportChart(chart)"
                            />

                            <KsIcon
                                v-if="props.dashboard?.id !== 'default'"
                                :tooltip="$t('dashboards.edition.chart')"
                            >
                                <KsButton
                                    data-test="sections-dashboards-edition-chart"
                                    tag="router-link"
                                    :to="{
                                        name: 'dashboards/update',
                                        params: {dashboard: props.dashboard?.id},
                                        query: {highlight: chart.id}}"
                                    :aria-label="$t('dashboards.edition.chart')"
                                    :icon="Pencil"
                                    link
                                    class="chart-action"
                                />
                            </KsIcon>
                        </div>
                    </div>

                    <div :ref="(el) => observeChartBlock(el, chart.id)" class="chart-content">
                        <div v-if="notices[chart.id]?.warning" class="chart-warning">
                            <KsNoData :icon="AlertOutline" :title="$t('dashboards.dataUnavailable')">
                                {{ notices[chart.id]?.warning }}
                            </KsNoData>
                        </div>
                        <div class="chart-body" :class="{'is-hidden': Boolean(notices[chart.id]?.warning)}">
                            <component
                                v-if="activatedCharts.has(chart.id)"
                                :ref="(el: Element | ComponentPublicInstance | null) => registerChartComponent(el, chart.id)"
                                :is="TYPES[chart.type as keyof typeof TYPES]"
                                :chart
                                :dashboardId="dashboard.id"
                                :filters
                                :showDefault="props.showDefault"
                                v-bind="chartProps(chart)"
                            />
                            <KPIFrame v-else-if="isKPIChart(chart.type)" :chart />
                            <KsSkeleton
                                v-else
                                animated
                                :rows="3"
                                class="chart-placeholder"
                                :class="{'table-placeholder': chart.type === TABLE_CHART_TYPE, 'with-tabs': hasQuickFilters(chart)}"
                                :style="placeholderHeight(chart.id) ? {minHeight: `${placeholderHeight(chart.id)}px`} : undefined"
                            />
                        </div>
                    </div>
                </div>
            </div>
        </section>
    </div>
</template>

<script setup lang="ts">
    import {computed, provide, reactive, type ComponentPublicInstance} from "vue"

    import type {Dashboard, Chart} from "../composables/useDashboards"
    import {CHART_NOTICE_INJECTION_KEY, IGNORED_FILTERS_INJECTION_KEY, type ChartNotice, isKPIChart, isCanvasChart, isExportableChart, isPaginationEnabled, getChartTitle} from "../composables/useDashboards"
    import KPIFrame from "./KPIFrame.vue"
    import {hasQuickFilters, TABLE_CHART_TYPE} from "./quickFilters"
    import {useLazyChartBlocks} from "../composables/useLazyChartBlocks"
    import {TYPES} from "../dashboard-types"

    import {useRoute} from "vue-router"
    import {routeFamily} from "../../../utils/routeFamily"
    import {chartFiltersFromQuery} from "../../../utils/executionOrigin"
    import type {BrushRange} from "../../../utils/logsBrushMappers"
    const route = useRoute()

    import {KsDateAgo, KsNoData, KsSkeleton} from "@kestra-io/design-system"

    import {useDashboardStore} from "../../../stores/dashboard"
    const dashboardStore = useDashboardStore()

    import {useI18n} from "vue-i18n"
    import {useToast} from "../../../utils/toast"
    const {t, te} = useI18n({useScope: "global"})
    const toast = useToast()

    import Download from "vue-material-design-icons/Download.vue"
    import Pencil from "vue-material-design-icons/Pencil.vue"
    import AlertOutline from "vue-material-design-icons/AlertOutline.vue"
    import {QueryFilter} from "@kestra-io/kestra-sdk"

    interface ChartComponent {
        refresh(): void;
        exportChart?(): Chart;
        exportParameters?(): {pageNumber?: number; pageSize?: number; filters?: QueryFilter[]};
    }

    const chartsComponents = new Map<string, ChartComponent>()

    function isChartComponent(el: Element | ComponentPublicInstance | null): el is ComponentPublicInstance & ChartComponent {
        return el !== null && typeof Reflect.get(el, "refresh") === "function"
    }

    function registerChartComponent(el: Element | ComponentPublicInstance | null, chartId: string) {
        if (isChartComponent(el)) chartsComponents.set(chartId, el)
        else chartsComponents.delete(chartId)
    }

    // Only mounted charts are in the map, so a recycled one is skipped here and reloads when it scrolls back in.
    function refreshCharts() {
        chartsComponents.forEach((component) => component.refresh())
    }

    defineExpose({
        refreshCharts,
    })

    const emit = defineEmits<{
        "chart-select": [BrushRange | null]
    }>()

    const props = defineProps<{
        dashboard: Dashboard;
        charts?: Chart[];
        showDefault?: boolean;
        padding?: boolean;
        baseFilters?: QueryFilter[];
        selectableChartId?: string;
        brushStart?: string;
        brushEnd?: string;
    }>()

    const chartTypesById = computed(() => new Map((props.charts ?? []).map((chart) => [chart.id, chart.type])))

    const {activatedCharts, observeChartBlock, placeholderHeight} = useLazyChartBlocks(
        (chartId) => isCanvasChart(chartTypesById.value.get(chartId) ?? ""),
    )

    function chartProps(chart: Chart): Record<string, unknown> {
        if (chart.id !== props.selectableChartId) return {}
        return {
            selectable: true,
            brushStart: props.brushStart,
            brushEnd: props.brushEnd,
            onSelect: (range: BrushRange | null) => emit("chart-select", range),
        }
    }

    const labels = (chart: Chart) => ({
        title: getChartTitle(chart),
        description: chart?.chartOptions?.description,
    })

    const notifiedIgnoredFilters = new Map<string, string>()

    provide(IGNORED_FILTERS_INJECTION_KEY, (chartId, fields) => {
        const notified = fields.join(",")

        if (notifiedIgnoredFilters.get(chartId) === notified) {
            return
        }

        notifiedIgnoredFilters.set(chartId, notified)

        if (fields.length > 0) {
            const chart = props.charts?.find((candidate) => candidate.id === chartId)
            const filterLabels = fields.map((field) => te(`filter.${field}.label`) ? t(`filter.${field}.label`) : field)

            toast.warning(t("dashboards.ignoredFilters", {filters: filterLabels.join(", ")}, fields.length), chart ? getChartTitle(chart) : undefined)
        }
    })

    const notices = reactive<Record<string, ChartNotice>>({})

    const titleWarning = (chartId: string) => {
        const notice = notices[chartId]
        if (notice?.warning) {
            return notice.warning
        }
        return notice?.metadata?.truncated ? t("dashboards.dataTruncated", {rows: notice.metadata.rowsRead}) : undefined
    }

    provide(CHART_NOTICE_INJECTION_KEY, (chartId, notice) => {
        if (notice.metadata || notice.warning) {
            notices[chartId] = notice
        } else {
            delete notices[chartId]
        }
    })

    // Make the overview of flows/dashboard/namespace specific
    const filters = computed<QueryFilter[]>(() => {
        const baseFilters: QueryFilter[] = [...(props.baseFilters ?? [])]

        if (routeFamily(route.name) === "flows/update") {
            baseFilters.push({
                field: "namespace", operation: "EQUALS", value: route.params.namespace as string,
            })
            baseFilters.push({field: "flowId", operation: "EQUALS", value: route.params.id as string})
        }

        if (routeFamily(route.name) === "namespaces/update") {
            baseFilters.push({field: "namespace", operation: "PREFIX", value: route.params.id as string})
        }

        return baseFilters
    })

    // Without a page in the request, the export holds every row matching the filters.
    async function exportChart(chart: Chart, allRows = false) {
        const component = chartsComponents.get(chart.id)
        const {filters: chartFilters = [], ...pagination} = component?.exportParameters?.() ?? {}

        await dashboardStore.export(props.dashboard, component?.exportChart?.() ?? chart, {
            ...(allRows ? {} : pagination),
            filters: filters.value.concat(chartFiltersFromQuery(route.query), chartFilters),
        })
    }
</script>

<style scoped>

.dashboard-sections-container{
    container-type: inline-size;
}

section#charts {
    display: grid;
    gap: 1rem;
    grid-template-columns: repeat(3, 1fr);
    @container (min-width: 375px) {
        grid-template-columns: repeat(6, 1fr);
    }
    @container (min-width: 768px) {
        grid-template-columns: repeat(12, 1fr);
    }
    &.padding {
        padding: 0 2rem 1rem;
    }

    .dashboard-block {
        & > div {
            display: flex;
            flex-direction: column;
            height: 100%;
            padding: 1.25rem;
            background: var(--ks-bg-surface);
            border: 1px solid var(--ks-border-default);
            border-radius: var(--ks-radius-base);
            box-shadow: 0px 2px 4px 0px var(--ks-shadow-element);

            &.is-kpi {
                position: relative;

                #charts_buttons {
                    position: absolute;
                    top: 1.25rem;
                    right: 1.25rem;
                }
            }

        }

        .chart-header {
            display: flex;
            justify-content: space-between;
        }

        .chart-content {
            flex-grow: 1;
            position: relative;
        }

        .chart-warning {
            position: absolute;
            inset: 0;
            display: flex;
            align-items: center;
            justify-content: center;
        }

        .chart-body {
            display: contents;

            &.is-hidden {
                visibility: hidden;
            }
        }

        .chart-action {
            margin-inline-start: var(--ks-spacing-2);
        }

        #charts_buttons {
            display: flex;
            align-items: center;
            align-self: flex-start;
            opacity: 0;
            transition: opacity 0.2s ease;
        }

        &:hover #charts_buttons,
        & #charts_buttons:has([aria-expanded="true"]) {
            opacity: 1;
        }

        @media (hover: none) {
            #charts_buttons {
                opacity: 1;
            }
        }

        .chart-placeholder {
            min-height: 200px;

            &.table-placeholder {
                min-height: calc(200px + var(--ks-spacing-6));

                &.with-tabs {
                    font-size: var(--ks-font-size-xs);
                    min-height: calc(200px + 1lh + 2 * var(--ks-spacing-2));
                }
            }
        }

        #charts_heading {
            .chart-title {
                color: var(--ks-text-primary);
                font-size: var(--ks-font-size-md);
                font-weight: var(--ks-font-weight-bold);
            }
            small {
                color: var(--ks-text-secondary);
                font-size: var(--ks-font-size-xs);
                font-weight: 300;
            }
            .chart-title-line {
                display: inline-flex;
                align-items: center;
                gap: var(--ks-spacing-2);
            }
        }
    }

    .dash-width-1 {
        grid-column: span 1;
    }

    .dash-width-2 {
        grid-column: span 2;
    }

    .dash-width-3 {
        grid-column: span 3;
    }

    .dash-width-4,
    .dash-width-5,
    .dash-width-6,
    .dash-width-7,
    .dash-width-8,
    .dash-width-9,
    .dash-width-10,
    .dash-width-11,
    .dash-width-12 {
        grid-column: span 3;
    }

    @container (min-width: 375px) {
        .dash-width-4,
        .dash-width-5,
        .dash-width-6,
        .dash-width-7,
        .dash-width-8,
        .dash-width-9,
        .dash-width-10,
        .dash-width-11,
        .dash-width-12 {
            grid-column: span 6;
        }
    }

    @container (min-width: 768px) {
        .dash-width-4 {
            grid-column: span 4;
        }

        .dash-width-5 {
            grid-column: span 5;
        }

        .dash-width-6 {
            grid-column: span 6;
        }

        .dash-width-7 {
            grid-column: span 7;
        }

        .dash-width-8 {
            grid-column: span 8;
        }

        .dash-width-9 {
            grid-column: span 9;
        }

        .dash-width-10 {
            grid-column: span 10;
        }

        .dash-width-11 {
            grid-column: span 11;
        }

        .dash-width-12 {
            grid-column: span 12;
        }
    }
}
</style>
