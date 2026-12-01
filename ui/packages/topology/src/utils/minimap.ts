import {isNode, type Edge, type Node, type ViewportTransform} from "@vue-flow/core"
import type {Rect, Size} from "./openingView"
import {getStatusStyle, pickWorstState} from "./status"
import {afterLastDot} from "./utils"
import type {GraphExecution} from "./vueFlowUtils"

export interface MinimapItem extends Rect {
    isLane: boolean
    taskId: string
}

export interface MinimapTransform {
    scale: number
    offsetX: number
    offsetY: number
}

export interface Point {
    x: number
    y: number
}

const LANE_TYPES = new Set(["cluster"])
const SKIPPED_TYPES = new Set(["dot"])

export function minimapItems(elements: (Node | Edge)[], rects: Map<string, Rect>): MinimapItem[] {
    return elements
        .filter(isNode)
        .filter((node) => !node.hidden && !SKIPPED_TYPES.has(node.type ?? ""))
        .flatMap((node) => {
            const rect = rects.get(node.id)
            if (!rect || !rect.width || !rect.height) return []
            return [{...rect, isLane: LANE_TYPES.has(node.type ?? ""), taskId: afterLastDot(node.id) ?? node.id}]
        })
}

export function minimapTransform(bounds: Rect, size: Size): MinimapTransform {
    const scale = Math.min(size.width / Math.max(bounds.width, 1), size.height / Math.max(bounds.height, 1))
    return {
        scale,
        offsetX: (size.width - bounds.width * scale) / 2 - bounds.x * scale,
        offsetY: (size.height - bounds.height * scale) / 2 - bounds.y * scale,
    }
}

export function toMinimapRect(rect: Rect, transform: MinimapTransform): Rect {
    return {
        x: rect.x * transform.scale + transform.offsetX,
        y: rect.y * transform.scale + transform.offsetY,
        width: rect.width * transform.scale,
        height: rect.height * transform.scale,
    }
}

export function toFlowPoint(point: Point, transform: MinimapTransform): Point {
    return {
        x: (point.x - transform.offsetX) / transform.scale,
        y: (point.y - transform.offsetY) / transform.scale,
    }
}

export function visibleFlowRect(viewport: ViewportTransform, container: Size): Rect {
    return {
        x: -viewport.x / viewport.zoom,
        y: -viewport.y / viewport.zoom,
        width: container.width / viewport.zoom,
        height: container.height / viewport.zoom,
    }
}

export function stateTokensByTaskId(execution?: GraphExecution): Map<string, string> {
    const statesByTaskId = new Map<string, string[]>()
    for (const taskRun of execution?.taskRunList ?? []) {
        const state = taskRun.state?.current
        if (!state) continue
        statesByTaskId.set(taskRun.taskId, [...(statesByTaskId.get(taskRun.taskId) ?? []), state])
    }
    const tokens = new Map<string, string>()
    statesByTaskId.forEach((states, taskId) => {
        const style = getStatusStyle(pickWorstState(states))
        if (style) tokens.set(taskId, style.chipVar ?? style.textVar)
    })
    return tokens
}
