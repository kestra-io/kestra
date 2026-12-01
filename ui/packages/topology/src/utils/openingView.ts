import {isNode, type Edge, type Node, type ViewportTransform} from "@vue-flow/core"
import {CLUSTER_PREFIX, OPENING_VIEW, READABLE_ZOOM} from "./constants"
import {afterLastDot} from "./utils"
import type {GraphExecution} from "./vueFlowUtils"

export interface Rect {
    x: number
    y: number
    width: number
    height: number
}

export interface Size {
    width: number
    height: number
}

type Axis = "x" | "y"

const EXTENT: Record<Axis, "width" | "height"> = {x: "width", y: "height"}

function pixels(value: unknown): number {
    return typeof value === "number" ? value : parseFloat(String(value ?? 0)) || 0
}

export function layoutRects(elements: (Node | Edge)[]): Map<string, Rect> {
    const nodes = new Map(elements.filter(isNode).map((node) => [node.id, node]))
    const rects = new Map<string, Rect>()

    function absoluteRect(node: Node): Rect {
        const known = rects.get(node.id)
        if (known) return known
        const style = (node.style ?? {}) as Record<string, unknown>
        const parent = node.parentNode ? nodes.get(node.parentNode) : undefined
        const origin = parent ? absoluteRect(parent) : {x: 0, y: 0}
        const rect = {
            x: origin.x + node.position.x,
            y: origin.y + node.position.y,
            width: pixels(style.width),
            height: pixels(style.height),
        }
        rects.set(node.id, rect)
        return rect
    }

    nodes.forEach(absoluteRect)
    return rects
}

export function graphBounds(rects: Map<string, Rect>): Rect | undefined {
    if (!rects.size) return undefined
    const all = [...rects.values()]
    const minX = Math.min(...all.map((rect) => rect.x))
    const minY = Math.min(...all.map((rect) => rect.y))
    const maxX = Math.max(...all.map((rect) => rect.x + rect.width))
    const maxY = Math.max(...all.map((rect) => rect.y + rect.height))
    return {x: minX, y: minY, width: maxX - minX, height: maxY - minY}
}

export function fitZoom(bounds: Rect, container: Size): number {
    const margin = 1 + OPENING_VIEW.FIT_VIEW_PADDING
    return Math.min(
        container.width / (bounds.width * margin),
        container.height / (bounds.height * margin),
    )
}

export function isLargeGraph(bounds: Rect, container: Size): boolean {
    return fitZoom(bounds, container) < READABLE_ZOOM
}

function clampAxis(offset: number, bounds: Rect, container: Size, axis: Axis, zoom: number): number {
    const extent = EXTENT[axis]
    const start = bounds[axis] * zoom
    const end = (bounds[axis] + bounds[extent]) * zoom
    const available = container[extent]
    if (end - start + 2 * OPENING_VIEW.PADDING_PX <= available) return (available - start - end) / 2
    return Math.min(OPENING_VIEW.PADDING_PX - start, Math.max(available - OPENING_VIEW.PADDING_PX - end, offset))
}

function centerOn(rect: Rect, container: Size, axis: Axis, zoom: number): number {
    const extent = EXTENT[axis]
    return container[extent] / 2 - (rect[axis] + rect[extent] / 2) * zoom
}

export function startViewport(rects: Map<string, Rect>, bounds: Rect, container: Size, isHorizontal: boolean): ViewportTransform {
    const zoom = READABLE_ZOOM
    const flow: Axis = isHorizontal ? "x" : "y"
    const cross: Axis = isHorizontal ? "y" : "x"
    const crossExtent = EXTENT[cross]
    const firstNodes = [...rects.values()].filter((rect) => rect[flow] <= bounds[flow] + 1)
    const crossStart = Math.min(...firstNodes.map((rect) => rect[cross]))
    const crossEnd = Math.max(...firstNodes.map((rect) => rect[cross] + rect[crossExtent]))
    const firstNodesRect = {...bounds, [cross]: crossStart, [crossExtent]: crossEnd - crossStart}
    const viewport = {zoom} as ViewportTransform
    viewport[flow] = OPENING_VIEW.PADDING_PX - bounds[flow] * zoom
    viewport[cross] = clampAxis(centerOn(firstNodesRect, container, cross, zoom), bounds, container, cross, zoom)
    return viewport
}

export function centeredViewport(target: Rect, bounds: Rect, container: Size): ViewportTransform {
    const zoom = READABLE_ZOOM
    return {
        x: clampAxis(centerOn(target, container, "x", zoom), bounds, container, "x", zoom),
        y: clampAxis(centerOn(target, container, "y", zoom), bounds, container, "y", zoom),
        zoom,
    }
}

export function isRectInView(rect: Rect, viewport: ViewportTransform, container: Size): boolean {
    const left = rect.x * viewport.zoom + viewport.x
    const top = rect.y * viewport.zoom + viewport.y
    return left >= 0
        && top >= 0
        && left + rect.width * viewport.zoom <= container.width
        && top + rect.height * viewport.zoom <= container.height
}

export function firstRunningTaskId(execution?: GraphExecution): string | undefined {
    const running = (execution?.taskRunList ?? []).filter((taskRun) => taskRun.state?.current === "RUNNING")
    const parentIds = new Set(running.map((taskRun) => taskRun.parentTaskRunId))
    return running.find((taskRun) => !parentIds.has(taskRun.id))?.taskId
}

export function ancestorLaneUids(uid: string): string[] {
    const parts = uid.split(".")
    return parts.slice(1).map((_, index) => parts.slice(0, index + 1).join("."))
}

export function findTaskUid(taskId: string, uids: string[]): string | undefined {
    return uids.find((uid) => afterLastDot(uid) === taskId)
}

export function visibleRect(uid: string, rects: Map<string, Rect>): Rect | undefined {
    for (const candidate of [uid, ...ancestorLaneUids(uid).reverse()]) {
        const rect = rects.get(candidate) ?? rects.get(CLUSTER_PREFIX + candidate)
        if (rect) return rect
    }
    return undefined
}
