<template>
    <div
        class="topology-minimap nopan nowheel nodrag"
        data-test="topology-minimap"
        role="img"
        :aria-label="$t('topology-graph.minimap')"
        :style="{width: `${MINIMAP.WIDTH_PX}px`, height: `${MINIMAP.HEIGHT_PX}px`}"
        @pointerdown="onPointerDown"
        @pointermove="onPointerMove"
        @pointerup="onPointerUp"
        @pointercancel="onPointerUp"
    >
        <canvas ref="graphCanvas" class="topology-minimap-layer" />
        <canvas ref="viewportCanvas" class="topology-minimap-layer" />
    </div>
</template>

<script lang="ts" setup>
    import {computed, onBeforeUnmount, onMounted, ref, watch} from "vue"
    import type {Viewport} from "@xyflow/vue"
    import {cssVar} from "@kestra-io/design-system"
    import {useThemeRevision} from "../composables/useThemeRevision"
    import {MINIMAP} from "../utils/constants"
    import {minimapTransform, toFlowPoint, toMinimapRect, visibleFlowRect, type MinimapItem, type Point} from "../utils/minimap"
    import type {Rect, Size} from "../utils/openingView"

    const props = defineProps<{
        items: MinimapItem[];
        bounds: Rect;
        stateTokens: Map<string, string>;
        viewport: Viewport;
        container: Size;
    }>()

    const emit = defineEmits<{
        (event: "pan", center: Point): void;
    }>()

    defineOptions({name: "TopologyMinimap"})

    const SIZE: Size = {width: MINIMAP.WIDTH_PX, height: MINIMAP.HEIGHT_PX}
    const TASK_TOKEN = "--ks-border-strong"
    const LANE_TOKEN = "--ks-border-default"
    const VIEWPORT_TOKEN = "--ks-border-focus"

    const graphCanvas = ref<HTMLCanvasElement>()
    const viewportCanvas = ref<HTMLCanvasElement>()
    const transform = computed(() => minimapTransform(props.bounds, SIZE))
    const themeRevision = useThemeRevision()
    let pendingFrame: number | undefined
    let activePointerId: number | undefined

    function context(canvas?: HTMLCanvasElement) {
        if (!canvas) return null
        const ratio = window.devicePixelRatio || 1
        const width = Math.round(SIZE.width * ratio)
        const height = Math.round(SIZE.height * ratio)
        if (canvas.width !== width || canvas.height !== height) {
            canvas.width = width
            canvas.height = height
        }
        const drawing = canvas.getContext("2d")
        drawing?.setTransform(ratio, 0, 0, ratio, 0, 0)
        drawing?.clearRect(0, 0, SIZE.width, SIZE.height)
        return drawing
    }

    function drawGraph() {
        pendingFrame = undefined
        const drawing = context(graphCanvas.value)
        if (!drawing) return
        const laneColor = cssVar(LANE_TOKEN)
        const taskColor = cssVar(TASK_TOKEN)
        drawing.lineWidth = 1
        for (const item of props.items) {
            const rect = toMinimapRect(item, transform.value)
            if (item.isLane) {
                drawing.strokeStyle = laneColor
                drawing.strokeRect(rect.x, rect.y, rect.width, rect.height)
                continue
            }
            const stateToken = props.stateTokens.get(item.taskId)
            drawing.fillStyle = stateToken ? cssVar(stateToken) : taskColor
            drawing.fillRect(rect.x, rect.y, Math.max(rect.width, 1), Math.max(rect.height, 1))
        }
    }

    function scheduleGraphDraw() {
        if (pendingFrame !== undefined) return
        pendingFrame = requestAnimationFrame(drawGraph)
    }

    function drawViewport() {
        const drawing = context(viewportCanvas.value)
        if (!drawing || !props.container.width || !props.container.height) return
        const rect = toMinimapRect(visibleFlowRect(props.viewport, props.container), transform.value)
        drawing.strokeStyle = cssVar(VIEWPORT_TOKEN)
        drawing.lineWidth = 2
        drawing.strokeRect(rect.x, rect.y, rect.width, rect.height)
    }

    function panTo(event: PointerEvent) {
        const box = (event.currentTarget as HTMLElement).getBoundingClientRect()
        emit("pan", toFlowPoint({x: event.clientX - box.left, y: event.clientY - box.top}, transform.value))
    }

    function onPointerDown(event: PointerEvent) {
        if (event.button !== 0) return
        activePointerId = event.pointerId
        ;(event.currentTarget as HTMLElement).setPointerCapture?.(event.pointerId)
        panTo(event)
    }

    function onPointerMove(event: PointerEvent) {
        if (event.pointerId === activePointerId) panTo(event)
    }

    function onPointerUp(event: PointerEvent) {
        if (event.pointerId !== activePointerId) return
        activePointerId = undefined
        ;(event.currentTarget as HTMLElement).releasePointerCapture?.(event.pointerId)
    }

    watch(() => [props.items, props.bounds, props.stateTokens, themeRevision.value], scheduleGraphDraw)
    watch(() => [props.viewport, props.container, transform.value, themeRevision.value], drawViewport, {deep: true})

    onMounted(() => {
        drawGraph()
        drawViewport()
    })

    onBeforeUnmount(() => {
        if (pendingFrame !== undefined) cancelAnimationFrame(pendingFrame)
    })
</script>

<style scoped>
    .topology-minimap {
        position: relative;
        box-sizing: content-box;
        overflow: hidden;
        cursor: pointer;
        touch-action: none;
        background: var(--ks-bg-surface);
        border: 1px solid var(--ks-border-default);
        border-radius: var(--ks-radius-base);
        box-shadow: 0 0.25rem 0.5rem var(--ks-shadow-elevated);
    }

    .topology-minimap-layer {
        position: absolute;
        inset: 0;
        width: 100%;
        height: 100%;
    }
</style>
