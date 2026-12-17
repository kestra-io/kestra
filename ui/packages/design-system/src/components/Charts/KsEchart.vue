<template>
    <div
        ref="wrapperRef"
        v-ks-loading="loading"
        class="ks-chart-wrapper"
        v-bind="$attrs"
        @mousemove="onMousemove"
        @mouseleave="hide"
    >
        <VChart
            data-test="ks-echart-echarts-click"
            v-if="canRender"
            ref="vChartRef"
            class="ks-chart__inner"
            :theme="currentTheme"
            :option="effectiveOption"
            :initOptions="initOptions"
            autoresize
            @mouseover="onMouseover"
            @mouseout="onMouseout"
            @click="emit('echarts-click', $event)"
        />

        <KsTooltip
            v-if="tooltipType === TooltipType.EXTERNAL"
            trigger="manual"
            transition="none"
            :visible="tooltipVisible"
            :content="tooltipContent"
            :rawContent="true"
            :enterable="false"
            placement="bottom"
            popperClass="ks-chart-tooltip"
            :virtualRef="virtualRef"
            virtualTriggering
            :popperOptions="tooltipPopperOptions"
        />
    </div>
</template>

<script setup lang="ts">
    import {ref, computed, onMounted, onUnmounted, watch} from "vue"

    import {useDevicePixelRatio, useElementSize} from "@vueuse/core"
    import VChart from "vue-echarts"
    import {use, type ECharts} from "echarts/core"
    import {CanvasRenderer, SVGRenderer} from "echarts/renderers"
    import type CanvasPainter from "zrender/lib/canvas/Painter"
    import type {ZRCanvasRenderingContext} from "zrender/lib/core/types.js"
    import {GridComponent, TooltipComponent, LegendComponent, DataZoomComponent, GraphicComponent} from "echarts/components"

    import {vKsLoading} from "../Feedback/KsLoading"
    import KsTooltip from "../Feedback/KsTooltip.vue"
    import KsTheme from "./ksTheme.ts"
    import {categoryLabel, deepMerge, buildDisabledFeaturesOverride, ChartFeature, TooltipType, ChartRenderer} from "../../utils/chart"
    import {escapeHtml} from "../../utils/lang"

    defineOptions({inheritAttrs: false})

    use([CanvasRenderer, SVGRenderer, GridComponent, GraphicComponent, TooltipComponent, LegendComponent, DataZoomComponent])

    export interface KsChartSeriesItem {
        name?: string
        [key: string]: unknown
    }

    const emit = defineEmits<{
        "echarts-mouseover": [params: unknown]
        "echarts-mouseout": [params: unknown]
        "echarts-click": [params: unknown]
    }>()

    const props = withDefaults(
        defineProps<{
            /** Final ECharts option object to render. */
            options: Record<string, unknown>
            /** Show the loading overlay. */
            loading?: boolean
            /** Tooltip rendering mode. EXTERNAL uses KsTooltip (ideal for mini/sparkline charts). */
            tooltipType?: TooltipType
            /** EXTERNAL only: anchor the tooltip below the chart and keep it visible on hover, instead of following the cursor over bars/slices. */
            stickyTooltip?: boolean
            /** Features to disable (LEGEND, AXIS, AXIS_SPLITLINE, TOOLTIP). */
            disableFeatures?: ChartFeature[]
            /** Raw series data — if not provided as options. */
            data?: KsChartSeriesItem[] | null,
            renderer?: ChartRenderer
            /** Upper bound for the canvas pixel ratio. Trades a little sharpness on high-DPI screens for a much smaller canvas; leave unset to render at full device resolution. */
            maxPixelRatio?: number
            /** EXTERNAL only: text shown for a series, or a pie slice, in the tooltip; returning undefined keeps the default formatting of its name. */
            seriesLabel?: (name: string) => string | undefined
        }>(),
        {
            loading: false,
            tooltipType: TooltipType.NATIVE,
            stickyTooltip: false,
            disableFeatures: () => [],
            data: null,
            renderer: ChartRenderer.CANVAS,
            maxPixelRatio: undefined,
            seriesLabel: undefined,
        },
    )

    const cappedPixelRatio = (ratio: number): number => {
        if (props.maxPixelRatio === undefined) {
            return ratio
        } else {
            return Math.min(ratio, props.maxPixelRatio)
        }
    }

    const {pixelRatio} = useDevicePixelRatio()

    // A canvas backing store costs width × height × pixelRatio² bytes, so capping the ratio is the cheapest way to keep
    // a page holding many charts affordable on a high-DPI screen.
    // Read from window rather than pixelRatio: a reactive initOptions makes vue-echarts re-create the chart on every zoom.
    const initOptions = computed(() => ({
        renderer: props.renderer,
        devicePixelRatio: cappedPixelRatio(window.devicePixelRatio || 1),
    }))

    const isDark = ref(false)

    function detectDark() {
        isDark.value = document.documentElement.classList.contains("dark")
    }

    let observer: MutationObserver | null = null

    onMounted(() => {
        detectDark()
        observer = new MutationObserver(detectDark)
        observer.observe(document.documentElement, {attributes: true, attributeFilter: ["class"]})
    })

    onUnmounted(() => {
        observer?.disconnect()
    })

    const effectiveOption = computed(() => {
        let base = props.options

        if (props.tooltipType === TooltipType.EXTERNAL) {
            const userTooltip = typeof base.tooltip === "object" && base.tooltip !== null ? base.tooltip as Record<string, unknown> : {}
            base = {
                ...base,
                tooltip: {
                    trigger: "axis",
                    ...userTooltip,
                    confine: false,
                    position: () => [-9999, -9999],
                    formatter: (params: unknown) => {
                        tooltipContent.value = buildContentFromParams(params)
                        if (props.stickyTooltip) tooltipVisible.value = true
                        return " "
                    },
                },
            }
        }

        if (props.disableFeatures && props.disableFeatures.length > 0) {
            base = deepMerge(base, buildDisabledFeaturesOverride(props.disableFeatures, base))
        }

        return base
    })

    const currentTheme = computed(() => {
        void isDark.value
        return KsTheme()
    })

    const vChartRef = ref<InstanceType<typeof VChart> | null>(null)
    const wrapperRef = ref<HTMLElement | null>(null)
    const tooltipVisible = ref(false)
    const tooltipContent = ref("")
    const cursor = ref({x: 0, y: 0})

    const virtualRef = computed(() => ({
        getBoundingClientRect: () => props.stickyTooltip && wrapperRef.value
            ? wrapperRef.value.getBoundingClientRect()
            : new DOMRect(cursor.value.x, cursor.value.y, 0, 0),
    }))

    const tooltipPopperOptions = {
        modifiers: [
            {name: "flip", options: {rootBoundary: "viewport", padding: 8}},
            {name: "preventOverflow", options: {rootBoundary: "viewport", padding: 8}},
        ],
    }

    const {width, height} = useElementSize(wrapperRef)
    const canRender = ref(false)
    let stopSizeWatch: (() => void) | null = null
    stopSizeWatch = watch([width, height], ([w, h]) => {
        if (w > 0 && h > 0) {
            canRender.value = true
            stopSizeWatch?.()
        }
    }, {immediate: true})

    interface EChartsTooltipParam {
        seriesName?: string
        seriesType?: string
        seriesIndex?: number
        name?: string
        value?: unknown
        color?: string
        marker?: string
        /** Present only for pie/donut chart items. */
        percent?: number
    }

    /** Resolves the ECharts `tooltip.valueFormatter` option, honored by the external tooltip: per series first, then chart-wide. */
    function seriesValueFormatter(seriesIndex?: number): ((value: unknown) => string) | undefined {
        const series = props.options.series
        const seriesTooltip = seriesIndex === undefined ? undefined : (Array.isArray(series) ? series[seriesIndex] : undefined)?.tooltip as Record<string, unknown> | undefined
        const chartTooltip = props.options.tooltip as Record<string, unknown> | undefined
        const formatter = seriesTooltip?.valueFormatter ?? chartTooltip?.valueFormatter
        return typeof formatter === "function" ? formatter as (value: unknown) => string : undefined
    }

    function displayName(name: string): string {
        return escapeHtml(props.seriesLabel?.(name) ?? categoryLabel(name))
    }

    function buildContentFromParams(params: unknown): string {
        const list: EChartsTooltipParam[] = Array.isArray(params) ? params : [params as EChartsTooltipParam]
        if (!list.length) return ""

        const isPie = list[0]?.percent !== undefined

        const rows: string[] = []
        const category = list[0]?.name ?? ""

        if (category) {
            rows.push(`<div style="margin-bottom:6px;font-weight:600;color:var(--ks-text-primary)">${isPie ? displayName(category) : escapeHtml(category)}</div>`)
        }

        for (const p of list) {
            const rawValue = Array.isArray(p.value) ? p.value[1] : p.value
            if (rawValue === 0 || rawValue === undefined || rawValue === null) {
                continue
            }
            const valueFormatter = seriesValueFormatter(p.seriesIndex)
            const value = escapeHtml(valueFormatter ? valueFormatter(rawValue) : rawValue)
            const swatch = p.seriesType === "line"
                ? `<span style="display:inline-block;width:10px;height:2px;border-radius:2px;background:${escapeHtml(p.color ?? "currentColor")};flex-shrink:0"></span>`
                : `<span style="display:inline-block;width:10px;height:10px;border-radius:2px;background:${escapeHtml(p.color ?? "currentColor")};flex-shrink:0"></span>`
            const label = isPie ? "" : displayName(p.seriesName ?? "")
            const suffix = isPie ? ` (${p.percent}%)` : ""
            rows.push(
                `<div style="display:flex;align-items:center;gap:6px;line-height:18px;white-space:nowrap">${swatch}<span style="flex:1">${label}</span><span style="margin-left:12px">${value}${suffix}</span></div>`,
            )
        }

        return `<div style="font-size:var(--ks-font-size-2xs);color:var(--ks-text-secondary);font-variant-numeric:tabular-nums">${rows.join("")}</div>`
    }

    function onMousemove(event: MouseEvent) {
        cursor.value = {x: event.clientX, y: event.clientY}
    }

    function hide() {
        tooltipVisible.value = false
    }

    function onMouseover(params: unknown) {
        if (!props.stickyTooltip) tooltipVisible.value = true
        emit("echarts-mouseover", params)
    }

    function onMouseout(params: unknown) {
        if (!props.stickyTooltip) hide()
        emit("echarts-mouseout", params)
    }

    function onZrMousemove(event: {target?: unknown}) {
        if (!event.target) hide()
    }

    let boundZr: ReturnType<ECharts["getZr"]> | null = null

    function bindZr(chart?: ECharts) {
        boundZr?.off("mousemove", onZrMousemove)
        boundZr?.off("globalout", hide)
        boundZr = chart && props.tooltipType === TooltipType.EXTERNAL ? chart.getZr() : null
        if (!props.stickyTooltip) boundZr?.on("mousemove", onZrMousemove)
        boundZr?.on("globalout", hide)
    }

    watch(() => vChartRef.value?.chart as ECharts | undefined, (chart) => bindZr(chart), {immediate: true})

    /** zrender fixes the canvas pixel ratio at init with no setter, and re-initialising on zoom would drop the layout, camera and listeners callers set on the instance. */
    watch(pixelRatio, (ratio) => {
        const painter = (vChartRef.value?.chart as ECharts | undefined)?.getZr().painter as CanvasPainter | undefined
        const dpr = cappedPixelRatio(ratio)
        if (painter?.type !== "canvas" || painter.dpr === dpr) {
            return
        }
        painter.dpr = dpr
        painter.eachLayer((layer) => {
            const ctx = layer.ctx as ZRCanvasRenderingContext
            layer.dpr = ctx.dpr = dpr
            layer.resize(painter.getWidth(), painter.getHeight())
        })
        painter.refresh(true)
    })

    onUnmounted(() => bindZr())

    defineExpose({
        getEchartsInstance: (): ECharts | null => (vChartRef.value?.chart as ECharts) ?? null,
        exportAsImage: (type: "jpeg" | "png" = "png", filename?: string): void => {
            if (!vChartRef.value) return
            const dataUrl = vChartRef.value.getDataURL({type, pixelRatio: 2, backgroundColor: "transparent"})
            if (!dataUrl) return
            const link = document.createElement("a")
            link.href = dataUrl
            link.download = filename || `chart.${type}`
            document.body.appendChild(link)
            link.click()
            document.body.removeChild(link)
        },
    })
</script>

<style scoped>
    .ks-chart-wrapper {
        position: relative;
        width: 100%;
        height: 100%;
    }

    .ks-chart__inner {
        width: 100%;
        height: 100%;
    }

    :global(.ks-chart-tooltip) {
        max-width: min(20rem, 90vw);
        overflow-wrap: anywhere;
        pointer-events: none;
    }
</style>
