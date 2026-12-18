<template>
    <KsSkeleton v-if="loading && !generated && !props.short" animated :rows="3" class="empty" />

    <div
        v-else-if="generated?.results?.length"
        class="chart-wrapper"
        :class="{short: props.short}"
    >
        <div
            class="chart"
            :class="{short: props.short}"
            :style="props.short ? undefined : {height: `${chartHeight}px`}"
        >
            <ChartLegend
                v-if="showLegend"
                :items="legendItems"
                :chart="ksBarRef"
                :formatValue="isDurationAgg() ? durationUtils.humanDuration : formatNumber"
                @toggle="onLegendToggle"
            />
            <KsBar
                ref="ksBarRef"
                :maxPixelRatio="DASHBOARD_CHART_MAX_PIXEL_RATIO"
                class="canvas"
                :data="seriesData"
                :categories="categories"
                :loading="false"
                :stack="true"
                :options="echartsOption"
                :disableFeatures="[ChartFeature.AXIS_SPLITLINE]"
                :tooltipType="TooltipType.EXTERNAL"
                :seriesLabel="seriesLabel"
                @echarts-click="onChartClick"
            />
        </div>
        <div v-if="!props.short && canExpand" class="chart-footer">
            <KsButton data-test="bar-expanded" text size="small" :aria-expanded="expanded" @click="expanded = !expanded">
                <span class="expand-toggle">
                    {{ expanded ? $t("showLess") : `${$t("dashboards.viewAll")} (${totalNamespaces})` }}
                    <component :is="expanded ? ChevronUp : ChevronDown" :size="14" />
                </span>
            </KsButton>
        </div>
    </div>
    <KsNoData v-else :class="{empty: !props.short}" />
</template>

<script setup lang="ts">
    import {computed, ref, watch} from "vue"
    import {useRoute} from "vue-router"
    import {useI18n} from "vue-i18n"
    import {QueryFilter} from "@kestra-io/kestra-sdk"

    import {ChartFeature, KsBar, KsSkeleton, TooltipType, cssVar, durationUtils, type KsChartSeriesItem} from "@kestra-io/design-system"

    import {Chart, useChartGenerator} from "../composables/useDashboards"
    import {DASHBOARD_CHART_MAX_PIXEL_RATIO, DEFAULT_BAR_CATEGORY_LIMIT, byCategoryRank, categoryDisplayName, categoryRank, chartCategoryColors, formatNumber, rankStackedBars, useLegendToggle, toEchartsParams, type EchartsParams} from "../composables/charts"
    import {useChartDrillDown} from "../composables/chartDrillDown"
    import ChartLegend from "./ChartLegend.vue"
    import ChevronDown from "vue-material-design-icons/ChevronDown.vue"
    import ChevronUp from "vue-material-design-icons/ChevronUp.vue"
    import {useTheme} from "../../../composables/useTheme"

    defineOptions({inheritAttrs: false})

    const props = withDefaults(defineProps<{
        dashboardId?: string;
        chart: Chart;
        filters?: QueryFilter[];
        showDefault?: boolean;
        short?: boolean;
    }>(), {
        dashboardId: undefined,
        filters: () => [],
        showDefault: false,
        short: false,
    })

    const route = useRoute()
    const theme = useTheme()
    const {t} = useI18n()

    const {drillDown} = useChartDrillDown(props.chart, () => props.filters)

    const expanded = ref(false)

    const {data, chartOptions} = props.chart
    const colorByValues = computed(() => props.chart.chartOptions?.colorByValues)
    const byRank = computed(() => byCategoryRank(colorByValues.value))
    const {data: generated, loading, generate} = useChartGenerator(props.dashboardId, props)

    const aggregator = Object.entries(data?.columns ?? {}).filter(([_, v]) => v.agg)
    const isDurationAgg = () => aggregator[0][1].field === "DURATION"
    const isCountAgg = () => aggregator[0]?.[1]?.agg === "COUNT"

    const {onLegendToggle, legendSelected} = useLegendToggle()

    const categoryKey = chartOptions?.column ?? ""
    const stackKeys = Object.entries(data?.columns ?? {})
        .filter(([key, value]) => !value.agg && key !== categoryKey)
        .map(([key]) => key)
    const seriesLabel = (name: string) => categoryDisplayName(name, colorByValues.value, stackKeys.map((key) => data?.columns?.[key]))
    const valueKey = aggregator[0][0]
    const baseLimit = chartOptions?.limit ?? DEFAULT_BAR_CATEGORY_LIMIT

    const parsedData = computed(() =>
        rankStackedBars(generated.value?.results ?? [], {
            categoryKey,
            stackKeys,
            valueKey,
            limit: expanded.value ? 0 : baseLimit,
        }),
    )

    const totalNamespaces = computed(() => parsedData.value.categories.length + parsedData.value.othersCount)
    const canExpand = computed(() => totalNamespaces.value > baseLimit)

    const othersLabel = computed(() => `${t("dashboards.others")} · ${parsedData.value.othersCount}`)

    const categories = computed(() => {
        const cats = parsedData.value.categories
        return parsedData.value.othersCount > 0 ? [...cats, othersLabel.value] : cats
    })

    const orderedSeries = computed(() => [...parsedData.value.series].sort((a, b) => byRank.value(a.name, b.name)))

    const seriesColors = computed(() => chartCategoryColors(theme.value, parsedData.value.series.map((s) => s.name), colorByValues.value))

    const seriesData = computed<KsChartSeriesItem[]>(() => {
        const hasOthers = parsedData.value.othersCount > 0
        return orderedSeries.value.map((s) => ({
            name: s.name,
            data: s.data.map((v, idx) => {
                if (hasOthers && idx === s.data.length - 1) {
                    return {value: v, itemStyle: {color: cssVar("--ks-chart-skipped")}}
                }
                return v
            }),
            barWidth: 12,
            itemStyle: {
                color: seriesColors.value.get(s.name),
                borderColor: cssVar("--ks-bg-surface"),
                borderWidth: 1,
                borderRadius: 2,
            },
        }))
    })

    const showLegend = computed(() => !props.short && !!chartOptions?.legend?.enabled)

    const ROW_PITCH = 30
    const MIN_CHART_HEIGHT = 200
    const chartHeight = computed(() =>
        Math.max(MIN_CHART_HEIGHT, categories.value.length * ROW_PITCH + (showLegend.value ? 56 : 24)),
    )

    const legendItems = computed(() =>
        parsedData.value.series.map((s) => ({
            label: s.name,
            color: seriesColors.value.get(s.name) ?? "",
            count: s.data.reduce((acc, n) => acc + n, 0),
            displayName: seriesLabel(s.name),
            rank: categoryRank(s.name, colorByValues.value),
        })),
    )

    function leftTruncate(s: string, max: number): string {
        return s.length <= max ? s : "…" + s.slice(s.length - (max - 1))
    }

    function escapeHtml(s: string): string {
        return String(s).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
    }

    const echartsOption = computed((): Record<string, unknown> => {
        const showAxes = !props.short
        const axisLabelStyle = {color: cssVar("--ks-text-secondary"), fontSize: 11}

        return {
            grid: props.short
                ? {top: 2, right: 2, bottom: 2, left: 2, outerBoundsMode: "none"}
                : {left: "0", right: "4%", top: "5%", bottom: "3%", outerBoundsMode: "same"},
            xAxis: {
                type: "value",
                show: showAxes,
                ...(isCountAgg() ? {minInterval: 1} : {}),
                axisLine: {show: true, lineStyle: {color: cssVar("--ks-border-default")}},
                axisLabel: {
                    ...axisLabelStyle,
                    formatter: isDurationAgg() ? (v: number) => durationUtils.humanDuration(v) : formatNumber,
                },
            },
            yAxis: {
                type: "category",
                data: categories.value,
                inverse: true,
                show: showAxes,
                axisLine: {show: false},
                axisTick: {show: false},
                axisLabel: {
                    ...axisLabelStyle,
                    margin: 14,
                    formatter: (v: string) => leftTruncate(v, 28),
                },
            },
            tooltip: props.short
                ? {show: false}
                : {
                    trigger: "axis",
                    axisPointer: {type: "none"},
                    valueFormatter: (v: unknown) => isDurationAgg() ? durationUtils.humanDuration(Number(v)) : formatNumber(Number(v)),
                    formatter: (params: EchartsParams[]) => {
                        if (!params?.length) return ""
                        const isOthers = parsedData.value.othersCount > 0 && params[0].dataIndex === categories.value.length - 1
                        const categoryName = isOthers ? t("dashboards.others") : (params[0].name ?? "")
                        const nonZero = params.filter((p) => {
                            const val = typeof p.value === "number" ? p.value : (p.value as {value?: number} | undefined)?.value ?? 0
                            return val > 0
                        })
                        const rows = nonZero
                            .map((p) => {
                                const val = typeof p.value === "number" ? p.value : (p.value as {value?: number} | undefined)?.value ?? 0
                                const formatted = isDurationAgg() ? durationUtils.humanDuration(val) : formatNumber(val)
                                return `<span style="color:${cssVar("--ks-text-secondary")}">${escapeHtml(p.seriesName ?? "")}</span>: ${formatted}`
                            })
                            .join("<br/>")
                        const total = nonZero.reduce((acc: number, p) => {
                            const val = typeof p.value === "number" ? p.value : (p.value as {value?: number} | undefined)?.value ?? 0
                            return acc + val
                        }, 0)
                        const formattedTotal = isDurationAgg() ? durationUtils.humanDuration(total) : formatNumber(total)
                        return `<b>${escapeHtml(categoryName)}</b><br/>${rows}<br/><span style="color:${cssVar("--ks-text-secondary")}">${t("Total")}</span>: ${formattedTotal}`
                    },
                },
            legend: {
                show: false,
                selected: legendSelected(legendItems.value.map((item) => item.label)),
            },
        }
    })

    const ksBarRef = ref<InstanceType<typeof KsBar> | null>(null)

    const categoryColumn = computed(() =>
        data?.columns?.[chartOptions?.column ?? ""],
    )

    const stackColumn = computed(() => {
        const category = chartOptions?.column ?? ""
        const key = Object.entries(data?.columns ?? {})
            .find(([k, v]) => !v.agg && k !== category)?.[0]
        return key ? data?.columns?.[key] : undefined
    })

    function onChartClick(rawParams: unknown) {
        const params = toEchartsParams(rawParams)
        const isOthers = parsedData.value.othersCount > 0 && params.name === othersLabel.value
        if (isOthers) {
            expanded.value = true
            return
        }
        drillDown([
            {column: stackColumn.value, value: params.seriesName ?? ""},
            {column: categoryColumn.value, value: params.name ?? ""},
        ])
    }

    function refresh() {
        return generate()
    }

    defineExpose({refresh})

    watch(() => route.fullPath, () => refresh())
</script>

<style scoped>
    .chart-wrapper {
        &.short {
            height: 40px;
            overflow: hidden;
        }
    }

    .chart {
        display: flex;
        flex-direction: column;

        &.short {
            height: 40px;
        }

        .canvas {
            flex: 1;
            min-height: 0;
        }
    }

    .chart-footer {
        display: flex;
        justify-content: center;
        padding-top: var(--ks-spacing-2);
    }

    .expand-toggle {
        display: inline-flex;
        align-items: center;
        gap: var(--ks-spacing-1);
        font-weight: var(--ks-font-weight-regular);
        color: var(--ks-text-secondary);
    }

    .empty {
        min-height: 200px;
    }
</style>
