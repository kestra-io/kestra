<template>
    <div class="pie">
        <KsSkeleton v-if="loading && !generated" animated :rows="3" class="empty" />
        <div v-else-if="generated?.results?.length" class="chart">
            <KsPie
                ref="ksPieRef"
                :maxPixelRatio="DASHBOARD_CHART_MAX_PIXEL_RATIO"
                :data="pieData"
                :loading="false"
                :donut="chartOptions?.graphStyle !== 'PIE'"
                :radius="['52%', '80%']"
                :options="pieOptions"
                :disableFeatures="[ChartFeature.LEGEND]"
                :tooltipType="TooltipType.EXTERNAL"
                :seriesLabel="seriesLabel"
                @echarts-click="onSegmentClick"
            />
            <div class="pie-center-label">
                <div class="pie-center-label__total">{{ totalValue }}</div>
                <div v-if="showSuccessRatio" class="pie-center-label__success">{{ successRatio }}% {{ $t("success") }}</div>
            </div>
        </div>
        <KsNoData v-else class="empty" />

        <ChartLegend
            v-if="legendItems.length"
            :items="legendItems"
            :maxVisible="6"
            center
            :chart="ksPieRef"
            :formatValue="isDuration ? durationUtils.humanDuration : formatNumber"
        />
    </div>
</template>

<script setup lang="ts">
    import {computed, ref, watch} from "vue"
    import {useRoute} from "vue-router"

    import {KsPie, KsSkeleton, ChartFeature, TooltipType, dateUtils, durationUtils, type KsChartSeriesItem} from "@kestra-io/design-system"

    import {Chart, useChartGenerator} from "../composables/useDashboards"
    import {DASHBOARD_CHART_MAX_PIXEL_RATIO, byCategoryRank, categoryDisplayName, categoryRank, chartCategoryColors, formatNumber, toEchartsParams, type EchartsParams} from "../composables/charts"
    import type {Column} from "../types.ts"
    import {useChartDrillDown} from "../composables/chartDrillDown"
    import ChartLegend from "./ChartLegend.vue"
    import {useTheme} from "../../../composables/useTheme"
    import {QueryFilter} from "@kestra-io/kestra-sdk"

    defineOptions({inheritAttrs: false})

    const props = withDefaults(defineProps<{
        dashboardId?: string;
        chart: Chart;
        filters?: QueryFilter[];
        showDefault?: boolean;
    }>(), {
        dashboardId: undefined,
        filters: () => [],
        showDefault: false,
    })

    const route = useRoute()
    const theme = useTheme()

    const {drillDown} = useChartDrillDown(props.chart, () => props.filters)

    const {chartOptions} = props.chart
    const colorByValues = computed(() => props.chart.chartOptions?.colorByValues)
    const columns = props.chart.data?.columns ?? {}
    const isDuration = Object.values(columns).find((c: Column) => c.agg !== undefined)?.field === "DURATION"

    const aggregator = Object.entries(columns).reduce<{
        value?: {label: string; key: string};
        field?: {label: string; key: string};
    }>((result, [key, col]) => {
        result["agg" in col ? "value" : "field"] = {label: col.displayName ?? col.agg ?? "", key}
        return result
    }, {})

    const seriesLabel = (name: string) => categoryDisplayName(name, colorByValues.value, [columns[aggregator.field?.key ?? ""]])

    const ksPieRef = ref<InstanceType<typeof KsPie> | null>(null)
    const {data: generated, loading, generate} = useChartGenerator(props.dashboardId, props)

    function parseValue(value: unknown): string {
        const date = dateUtils.parseIso(value)
        return date.isValid() ? date.tz(dateUtils.currentTimezone()).format("YYYY-MM-DD") : String(value)
    }

    const pieData = computed<KsChartSeriesItem[]>(() => {
        const rawData = generated.value?.results
        if (!rawData) return []

        const results: Record<string, number> = Object.create(null)
        rawData.forEach((row) => {
            const field = parseValue(row[aggregator.field?.key ?? ""])
            results[field] = (results[field] || 0) + (row[aggregator.value?.key ?? ""] as number)
        })

        const names = Object.keys(results).sort(byCategoryRank(colorByValues.value))
        const colors = chartCategoryColors(theme.value, names, colorByValues.value)
        return names.map((name) => ({
            name,
            value: results[name],
            itemStyle: {color: colors.get(name)},
        }))
    })

    const total = computed(() => pieData.value.reduce((acc, item) => acc + Number(item.value), 0))

    const totalValue = computed(() =>
        isDuration ? durationUtils.humanDuration(total.value) : formatNumber(total.value),
    )

    const showSuccessRatio = computed(() => !isDuration && pieData.value.some((item) => item.name === "SUCCESS"))

    const successRatio = computed(() => {
        if (!total.value) return "0"
        const success = Number(pieData.value.find((item) => item.name === "SUCCESS")?.value ?? 0)
        return ((success / total.value) * 100).toFixed(1)
    })

    const legendItems = computed(() =>
        pieData.value.map((item) => ({
            label: String(item.name),
            color: (item.itemStyle as {color?: string} | undefined)?.color ?? "",
            count: Number(item.value),
            displayName: seriesLabel(String(item.name)),
            rank: categoryRank(String(item.name), colorByValues.value),
        })),
    )

    const pieOptions = computed(() => ({
        tooltip: {
            valueFormatter: (v: unknown) => isDuration ? durationUtils.humanDuration(Number(v)) : formatNumber(Number(v)),
            formatter: (params: EchartsParams) =>
                isDuration
                    ? `${params.name}: ${durationUtils.humanDuration(Number(params.value))} (${params.percent}%)`
                    : `${params.name}: ${formatNumber(Number(params.value))} (${params.percent}%)`,
        },
    }))

    const dimensionColumn = computed(() => {
        const dimensionKey = aggregator.field?.key
        return dimensionKey ? columns[dimensionKey] : undefined
    })

    function onSegmentClick(rawParams: unknown) {
        const params = toEchartsParams(rawParams)
        if (!params.name) return
        drillDown([{column: dimensionColumn.value, value: params.name}])
    }

    function refresh() {
        return generate()
    }

    defineExpose({refresh})

    watch(() => route.fullPath, () => refresh())
</script>

<style scoped>
    .pie {
        display: flex;
        flex-direction: column;
        height: 100%;
    }

    .empty {
        min-height: 200px;
    }

    .chart {
        position: relative;
        display: flex;
        align-items: center;
        justify-content: center;
        height: 231px;
        margin-top: -2rem;
        container-type: inline-size;
    }

    .pie-center-label {
        position: absolute;
        top: 50%;
        left: 50%;
        transform: translate(-50%, -50%);
        display: flex;
        flex-direction: column;
        align-items: center;
        pointer-events: none;
        z-index: 1;
        max-width: min(52%, 7rem);
        text-align: center;
        line-height: 1.2;
    }

    .pie-center-label__total {
        font-size: var(--ks-font-size-3xl);
        color: var(--ks-text-primary);
        font-weight: 700;
        white-space: nowrap;
    }

    .pie-center-label__success {
        font-size: var(--ks-font-size-2xs);
        color: var(--ks-text-success);
    }
</style>