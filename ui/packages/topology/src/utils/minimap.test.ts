import {describe, expect, it} from "vitest"
import type {Edge, Node} from "@vue-flow/core"
import {minimapItems, minimapTransform, stateTokensByTaskId, toFlowPoint, toMinimapRect, visibleFlowRect} from "./minimap"
import type {GraphExecution} from "./vueFlowUtils"

const SIZE = {width: 180, height: 120}

function node(id: string, type: string, hidden = false): Node {
    return {id, type, hidden, position: {x: 0, y: 0}} as Node
}

describe("minimapItems", () => {
    it("should keep lanes and tasks, and drop dots, hidden nodes and edges", () => {
        const elements = [
            node("cluster_lane", "cluster"),
            node("flow.lane.task", "task"),
            node("flow.dot", "dot"),
            node("flow.hidden", "task", true),
            {id: "edge", source: "a", target: "b"} as Edge,
        ]
        const rects = new Map([
            ["cluster_lane", {x: 0, y: 0, width: 400, height: 200}],
            ["flow.lane.task", {x: 20, y: 40, width: 218, height: 56}],
            ["flow.dot", {x: 300, y: 50, width: 5, height: 5}],
            ["flow.hidden", {x: 500, y: 50, width: 218, height: 56}],
        ])

        expect(minimapItems(elements, rects)).toEqual([
            {x: 0, y: 0, width: 400, height: 200, isLane: true, taskId: "cluster_lane"},
            {x: 20, y: 40, width: 218, height: 56, isLane: false, taskId: "task"},
        ])
    })
})

describe("minimapTransform", () => {
    it("should fit a wide graph to the width and centre it vertically", () => {
        const transform = minimapTransform({x: 100, y: 50, width: 1800, height: 300}, SIZE)

        expect(toMinimapRect({x: 100, y: 50, width: 1800, height: 300}, transform)).toEqual({x: 0, y: 45, width: 180, height: 30})
    })

    it("should fit a tall graph to the height and centre it horizontally", () => {
        const transform = minimapTransform({x: 0, y: 0, width: 300, height: 1200}, SIZE)

        expect(toMinimapRect({x: 0, y: 0, width: 300, height: 1200}, transform)).toEqual({x: 75, y: 0, width: 30, height: 120})
    })

    it("should map a minimap point back to the flow point drawn there", () => {
        const transform = minimapTransform({x: 100, y: 50, width: 1800, height: 300}, SIZE)

        expect(toFlowPoint({x: 90, y: 60}, transform)).toEqual({x: 1000, y: 200})
    })
})

describe("visibleFlowRect", () => {
    it("should give the part of the flow the canvas shows", () => {
        expect(visibleFlowRect({x: -200, y: 100, zoom: 0.5}, {width: 1000, height: 600}))
            .toEqual({x: 400, y: -200, width: 2000, height: 1200})
    })
})

describe("stateTokensByTaskId", () => {
    it("should tint each task with its worst run", () => {
        const execution = {
            taskRunList: [
                {id: "1", taskId: "each", state: {current: "SUCCESS"}},
                {id: "2", taskId: "each", state: {current: "FAILED"}},
                {id: "3", taskId: "next", state: {current: "RUNNING"}},
            ],
        } as GraphExecution

        expect(stateTokensByTaskId(execution)).toEqual(new Map([
            ["each", "--ks-status-error"],
            ["next", "--ks-status-running"],
        ]))
    })

    it("should tint nothing outside an execution", () => {
        expect(stateTokensByTaskId(undefined).size).toBe(0)
    })
})
