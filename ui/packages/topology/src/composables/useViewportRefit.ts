import {onMounted, onUnmounted} from "vue"
import type {Ref} from "vue"
import type {ViewportTransform, VueFlowStore} from "@vue-flow/core"
import {debounce} from "@kestra-io/design-system"

export const REFIT_DELAY_MS = 100

export type ViewStrategy = () => unknown

export function useViewportRefit(container: Ref<HTMLElement | undefined>, vueFlow: Pick<VueFlowStore, "fitView" | "viewport">) {
    let strategy: ViewStrategy | undefined
    let referenceView: ViewportTransform | undefined
    let containerSize: {width: number, height: number} | undefined
    let isHidden = false
    let isApplyPending = false
    let resizeObserver: ResizeObserver | undefined

    async function applyView(next: ViewStrategy) {
        strategy = next
        if (isHidden) {
            isApplyPending = true
            return
        }
        isApplyPending = false
        await next()
        referenceView = {...vueFlow.viewport.value}
    }

    function fitGraph() {
        return applyView(() => vueFlow.fitView())
    }

    function isReferenceView() {
        if (!referenceView) return false
        const {x, y, zoom} = vueFlow.viewport.value
        return Math.abs(x - referenceView.x) < 1
            && Math.abs(y - referenceView.y) < 1
            && Math.abs(zoom - referenceView.zoom) < 0.001
    }

    const reapplyAfterResize = debounce(() => {
        if (strategy && isReferenceView()) applyView(strategy)
    }, REFIT_DELAY_MS)

    onMounted(() => {
        if (!container.value) return
        resizeObserver = new ResizeObserver(([entry]) => {
            const {width, height} = entry.contentRect
            isHidden = !width || !height
            // A hidden panel measures 0, and fitting the graph into it would leave it unreadable once shown again.
            if (isHidden) return
            if (isApplyPending && strategy) {
                containerSize = {width, height}
                applyView(strategy)
                return
            }
            const resized = containerSize !== undefined && (containerSize.width !== width || containerSize.height !== height)
            containerSize = {width, height}
            if (resized) reapplyAfterResize()
        })
        resizeObserver.observe(container.value)
    })

    onUnmounted(() => {
        resizeObserver?.disconnect()
        reapplyAfterResize.cancel()
    })

    return {fitGraph, applyView}
}
