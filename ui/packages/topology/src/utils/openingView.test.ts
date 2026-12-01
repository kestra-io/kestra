import {describe, expect, it} from "vitest"
import type {Node} from "@vue-flow/core"
import {READABLE_ZOOM, OPENING_VIEW} from "./constants"
import {
    ancestorLaneUids,
    centeredViewport,
    firstRunningTaskId,
    graphBounds,
    isLargeGraph,
    isRectInView,
    layoutRects,
    startViewport,
    findTaskUid,
    visibleRect,
    type Rect,
} from "./openingView"
import type {GraphTaskRun} from "./vueFlowUtils"

const PAD = OPENING_VIEW.PADDING_PX
const CONTAINER = {width: 1000, height: 600}

function node(id: string, x: number, y: number, width: number, height: number, parentNode?: string): Node {
    return {id, position: {x, y}, style: {width: `${width}px`, height: `${height}px`}, parentNode} as Node
}

function rects(entries: Record<string, Rect>) {
    return new Map(Object.entries(entries))
}

function taskRun(id: string, taskId: string, state: string, parentTaskRunId?: string): GraphTaskRun {
    return {id, taskId, parentTaskRunId, state: {current: state}} as GraphTaskRun
}

describe("layoutRects", () => {
    it("should place nested nodes at the absolute position of their parent chain", () => {
        const result = layoutRects([
            node("cluster_a", 100, 50, 400, 300),
            node("cluster_a.b", 20, 30, 200, 100, "cluster_a"),
            node("a.b.c", 5, 10, 218, 56, "cluster_a.b"),
        ])

        expect(result.get("a.b.c")).toEqual({x: 125, y: 90, width: 218, height: 56})
    })
})

describe("isLargeGraph", () => {
    function boundsAtFitZoom(zoom: number): Rect {
        return {x: 0, y: 0, width: CONTAINER.width / (zoom * (1 + OPENING_VIEW.FIT_VIEW_PADDING)), height: 10}
    }

    it("should keep a graph that fits at the readable zoom small", () => {
        expect(isLargeGraph(boundsAtFitZoom(READABLE_ZOOM), CONTAINER)).toBe(false)
    })

    it("should treat a graph that only fits below the readable zoom as large", () => {
        expect(isLargeGraph(boundsAtFitZoom(0.749), CONTAINER)).toBe(true)
    })
})

describe("startViewport", () => {
    it("should anchor a horizontal graph on its left edge, centred on its first nodes", () => {
        const layout = rects({
            start: {x: 0, y: 1000, width: 5, height: 5},
            first: {x: 0, y: 980, width: 218, height: 56},
            far: {x: 4000, y: 0, width: 218, height: 2400},
        })

        const viewport = startViewport(layout, graphBounds(layout)!, CONTAINER, true)

        expect(viewport.zoom).toBe(READABLE_ZOOM)
        expect(viewport.x).toBe(PAD)
        expect(1008 * READABLE_ZOOM + viewport.y).toBeCloseTo(CONTAINER.height / 2)
    })

    it("should anchor a vertical graph on its top edge, centred on its first nodes", () => {
        const layout = rects({
            start: {x: 2000, y: 0, width: 5, height: 5},
            far: {x: 0, y: 3000, width: 4000, height: 56},
        })

        const viewport = startViewport(layout, graphBounds(layout)!, CONTAINER, false)

        expect(viewport.y).toBe(PAD)
        expect(2002.5 * READABLE_ZOOM + viewport.x).toBeCloseTo(CONTAINER.width / 2)
    })

    it("should never show empty space before the start of the graph", () => {
        const layout = rects({
            start: {x: 0, y: 0, width: 5, height: 5},
            far: {x: 4000, y: 0, width: 218, height: 3000},
        })

        const viewport = startViewport(layout, graphBounds(layout)!, CONTAINER, true)

        expect(viewport.y).toBe(PAD)
    })
})

describe("centeredViewport", () => {
    const bounds = {x: 0, y: 0, width: 8000, height: 4000}

    it("should centre on the target", () => {
        const target = {x: 4000, y: 2000, width: 200, height: 50}

        const viewport = centeredViewport(target, bounds, CONTAINER)

        expect(4100 * READABLE_ZOOM + viewport.x).toBeCloseTo(CONTAINER.width / 2)
        expect(2025 * READABLE_ZOOM + viewport.y).toBeCloseTo(CONTAINER.height / 2)
    })

    it("should stop at the edges of the graph instead of showing empty space", () => {
        const viewport = centeredViewport({x: 10, y: 10, width: 200, height: 50}, bounds, CONTAINER)

        expect(viewport).toEqual({x: PAD, y: PAD, zoom: READABLE_ZOOM})
    })
})

describe("isRectInView", () => {
    it("should only accept a rect entirely inside the container", () => {
        const viewport = {x: 0, y: 0, zoom: 1}

        expect(isRectInView({x: 10, y: 10, width: 100, height: 100}, viewport, CONTAINER)).toBe(true)
        expect(isRectInView({x: 950, y: 10, width: 100, height: 100}, viewport, CONTAINER)).toBe(false)
    })
})

describe("firstRunningTaskId", () => {
    it("should pick the first running leaf, skipping its running parents", () => {
        const execution = {taskRunList: [
            taskRun("1", "done", "SUCCESS"),
            taskRun("2", "parallel", "RUNNING"),
            taskRun("3", "child", "RUNNING", "2"),
            taskRun("4", "other", "RUNNING"),
        ]}

        expect(firstRunningTaskId(execution)).toBe("child")
    })

    it("should find nothing when no task runs", () => {
        expect(firstRunningTaskId({taskRunList: [taskRun("1", "done", "SUCCESS")]})).toBeUndefined()
    })
})

describe("ancestorLaneUids", () => {
    it("should list every lane enclosing a uid, outermost first", () => {
        expect(ancestorLaneUids("a.b.c")).toEqual(["a", "a.b"])
        expect(ancestorLaneUids("a")).toEqual([])
    })
})

describe("findTaskUid", () => {
    it("should find the graph uid running a task id", () => {
        expect(findTaskUid("b", ["a", "a.b"])).toBe("a.b")
        expect(findTaskUid("unknown", ["a", "a.b"])).toBeUndefined()
    })
})

describe("visibleRect", () => {
    const layout = rects({
        "cluster_a": {x: 0, y: 0, width: 500, height: 300},
        "a.b": {x: 20, y: 20, width: 218, height: 56},
    })

    it("should return the rect of a rendered node", () => {
        expect(visibleRect("a.b", layout)).toEqual(layout.get("a.b"))
    })

    it("should fall back to the nearest visible lane of a hidden node", () => {
        expect(visibleRect("a.hidden.c", layout)).toEqual(layout.get("cluster_a"))
    })
})
