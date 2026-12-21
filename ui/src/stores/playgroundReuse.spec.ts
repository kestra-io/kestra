import {describe, expect, it, vi} from "vitest"
import type {FlowGraph} from "@kestra-io/topology/vue-flow-utils"
import type {Execution} from "./executions"
import {checkReuse, ReuseBlocker, RunPosition, runPositions, runSummary, taskMarks, TaskMark, type ReuseContext} from "./playgroundReuse"

type Node = FlowGraph["nodes"][number]

/** A straight line of tasks, each node pointing to the next. */
function lineGraph(...taskIds: string[]): FlowGraph {
    return {
        nodes: taskIds.map(id => ({uid: id, task: {id}})),
        edges: taskIds.slice(1).map((id, index) => ({source: taskIds[index], target: id})),
    } as unknown as FlowGraph
}

const utils: ReuseContext["utils"] = {
    getNextTaskNodes: (graph: FlowGraph, node: Pick<Node, "uid">) =>
        graph.edges.filter(edge => edge.source === node.uid).flatMap(edge => graph.nodes.filter(next => next.uid === edge.target)),
    areTasksIdenticalInGraphUntilTask: vi.fn(() => true),
} as unknown as ReuseContext["utils"]

const run = (id: string, taskId: string, state: string, startDate = "2026-01-01T00:00:00Z", parentTaskRunId?: string) =>
    ({id, taskId, parentTaskRunId, state: {current: state, startDate, endDate: startDate}})

function execution(state: string, taskRunList: ReturnType<typeof run>[], kind = "NORMAL"): Execution {
    return {id: "source", kind, flowRevision: 1, state: {current: state}, taskRunList} as unknown as Execution
}

const flow = {inputs: [{id: "name", type: "STRING"}], labels: [], variables: {greeting: "hello"}}
const graph = lineGraph("extract", "transform", "assert", "load")

function check(source: Execution | undefined, taskId: string, overrides: Partial<ReuseContext> = {}) {
    return checkReuse({source, sourceFlow: flow, currentFlow: flow, sourceGraph: graph, currentGraph: graph, taskId, utils, ...overrides} as ReuseContext)
}

const failedAtAssert = execution("FAILED", [
    run("tr-extract", "extract", "SUCCESS", "2026-01-01T00:00:00Z"),
    run("tr-transform", "transform", "SUCCESS", "2026-01-01T00:00:01Z"),
    run("tr-assert", "assert", "FAILED", "2026-01-01T00:00:02Z"),
])

describe("reuse eligibility", () => {
    it("replays from the clicked task when it ran in the source", () => {
        expect(check(failedAtAssert, "assert")).toEqual({plan: {source: failedAtAssert, fromTaskId: "assert", taskRunId: "tr-assert"}})
    })

    it("replays from the failure when the clicked task comes after it and never ran", () => {
        expect(check(failedAtAssert, "load")).toEqual({plan: {source: failedAtAssert, fromTaskId: "assert", taskRunId: "tr-assert"}})
    })

    it("refuses a task that never ran and does not come after the failure", () => {
        const parallel: FlowGraph = {nodes: [...graph.nodes, {uid: "audit", task: {id: "audit"}}], edges: graph.edges} as unknown as FlowGraph

        expect(check(failedAtAssert, "audit", {currentGraph: parallel})).toEqual({blocker: ReuseBlocker.TASK_DID_NOT_RUN})
    })

    it("compares the graphs up to where the replay starts, so the failed task itself may have been fixed", () => {
        const identical = vi.mocked(utils.areTasksIdenticalInGraphUntilTask)
        identical.mockClear()

        check(failedAtAssert, "load")

        expect(identical).toHaveBeenCalledWith(graph, graph, "assert")
    })

    it("refuses a source whose tasks before the replay changed, instead of running every task", () => {
        vi.mocked(utils.areTasksIdenticalInGraphUntilTask).mockReturnValueOnce(false)

        expect(check(failedAtAssert, "assert")).toEqual({blocker: ReuseBlocker.TASKS_CHANGED})
    })

    it("refuses a source from a revision whose graph could not be loaded", () => {
        expect(check(failedAtAssert, "assert", {sourceGraph: undefined})).toEqual({blocker: ReuseBlocker.TASKS_CHANGED})
    })

    it.each([
        ["inputs", {...flow, inputs: [{id: "name", type: "INT"}]}],
        ["variables", {...flow, variables: {greeting: "hi"}}],
        ["labels", {...flow, labels: [{key: "team", value: "data"}]}],
    ])("refuses a source whose flow %s changed since", (_, sourceFlow) => {
        expect(check(failedAtAssert, "assert", {sourceFlow} as unknown as Partial<ReuseContext>)).toEqual({blocker: ReuseBlocker.DEFINITIONS_CHANGED})
    })

    describe("compares the flows as written, since the API fills in input defaults and lists labels while the editor parses YAML", () => {
        const yaml = (inputType: string, threshold: number) => `id: f
namespace: n
labels:
  team: data
inputs:
  - id: name
    type: ${inputType}
tasks:
  - id: assert
    type: io.kestra.plugin.core.execution.Assert
    conditions: ["{{ ${threshold} > 1 }}"]
`
        const sourceFlow = {inputs: [{id: "name", type: "STRING", required: true, isRadio: false}], labels: [{key: "team", value: "data"}], source: yaml("STRING", 5000)}

        it("reuses a source when only a task changed", () => {
            const currentFlow = {inputs: [{id: "name", type: "STRING"}], labels: {team: "data"}, source: yaml("STRING", 1000)}
            expect(check(failedAtAssert, "assert", {sourceFlow, currentFlow} as unknown as Partial<ReuseContext>)).toHaveProperty("plan")
        })

        it("refuses a source whose inputs changed", () => {
            const currentFlow = {inputs: [{id: "name", type: "INT"}], labels: {team: "data"}, source: yaml("INT", 1000)}
            expect(check(failedAtAssert, "assert", {sourceFlow, currentFlow} as unknown as Partial<ReuseContext>)).toEqual({blocker: ReuseBlocker.DEFINITIONS_CHANGED})
        })
    })

    it("refuses an execution that has not ended, but not a playground run stopped on a breakpoint", () => {
        const taskRuns = [run("tr-extract", "extract", "SUCCESS")]

        expect(check(execution("RUNNING", taskRuns), "extract")).toEqual({blocker: ReuseBlocker.STILL_RUNNING})
        expect(check(execution("BREAKPOINT", taskRuns), "extract")).toEqual({blocker: ReuseBlocker.STILL_RUNNING})
        expect(check(execution("BREAKPOINT", taskRuns, "PLAYGROUND"), "extract")).toHaveProperty("plan")
    })

    it("asks for a source when none is chosen", () => {
        expect(check(undefined, "extract")).toEqual({blocker: ReuseBlocker.NO_SOURCE})
    })
})

describe("playground run summary", () => {
    const replay = {
        state: {current: "BREAKPOINT"},
        taskRunList: [
            run("r-extract", "extract", "SUCCESS", "2026-01-01T00:00:00Z"),
            run("r-transform", "transform", "SUCCESS", "2026-01-01T00:00:01Z"),
            run("r-assert", "assert", "SUCCESS", "2026-01-02T00:00:00Z"),
            run("r-load", "load", "BREAKPOINT", "2026-01-02T00:00:01Z"),
        ],
    } as unknown as Execution

    it("counts the reused and the ran tasks, and names the task the run stopped after", () => {
        expect(runSummary(replay, ["r-extract", "r-transform"])).toEqual({state: "BREAKPOINT", taskId: "assert", ran: 1, reused: 2})
    })

    it("names the task a failed run failed at", () => {
        expect(runSummary(failedAtAssert, [])).toMatchObject({taskId: "assert", ran: 3, reused: 0})
    })

    it("marks a task waiting on a breakpoint as neither reused nor ran", () => {
        expect(taskMarks(replay, ["r-extract"])).toEqual(new Map([
            ["extract", TaskMark.REUSED],
            ["transform", TaskMark.RAN],
            ["assert", TaskMark.RAN],
        ]))
    })

    it("marks a task with several runs as failed if one failed, else as running if one still runs", () => {
        const loops = {taskRunList: [
            run("r-1", "each", "SUCCESS"), run("r-2", "each", "FAILED"), run("r-3", "each", "RUNNING"),
            run("r-4", "other", "RUNNING"), run("r-5", "other", "SUCCESS"),
        ]} as unknown as Execution

        expect(taskMarks(loops, [])).toEqual(new Map([["each", TaskMark.FAILED], ["other", TaskMark.RUNNING]]))
    })

    it("marks a task its runIf skipped as skipped, and leaves it out of the ran count", () => {
        const skipped = {
            state: {current: "SUCCESS"},
            taskRunList: [run("r-1", "extract", "SUCCESS"), run("r-2", "notify", "SKIPPED")],
        } as unknown as Execution

        expect(taskMarks(skipped, [])).toEqual(new Map([["extract", TaskMark.RAN], ["notify", TaskMark.SKIPPED]]))
        expect(runSummary(skipped, [])).toMatchObject({ran: 1, reused: 0})
    })

    it("says the run failed at the failed task, not at a skipped one before it", () => {
        const failedAfterSkip = {
            state: {current: "FAILED"},
            taskRunList: [run("r-1", "notify", "SKIPPED"), run("r-2", "publish", "FAILED")],
        } as unknown as Execution

        expect(runSummary(failedAfterSkip, [])).toMatchObject({taskId: "publish"})
    })
})

describe("playground run position", () => {
    it("is on the task that is running, not on the flowable task around it", () => {
        const running = execution("RUNNING", [
            run("tr-extract", "extract", "SUCCESS"),
            run("tr-each", "each", "RUNNING"),
            run("tr-transform", "transform", "RUNNING", undefined, "tr-each"),
        ])

        expect(runPositions(running)).toEqual(new Map([["transform", RunPosition.RUNNING]]))
    })

    it("is on the task the run is suspended on, not on the last one that ran", () => {
        const stopped = execution("BREAKPOINT", [
            run("tr-extract", "extract", "SUCCESS"),
            run("tr-transform", "transform", "BREAKPOINT"),
        ])
        const paused = execution("PAUSED", [run("tr-approve", "approve", "PAUSED")])

        expect(runPositions(stopped)).toEqual(new Map([["transform", RunPosition.BREAKPOINT]]))
        expect(runPositions(paused)).toEqual(new Map([["approve", RunPosition.PAUSED]]))
    })

    it("is nowhere once the run is over, even killed while suspended", () => {
        expect(runPositions(execution("SUCCESS", [run("tr-extract", "extract", "SUCCESS")])).size).toBe(0)
        expect(runPositions(execution("KILLED", [run("tr-transform", "transform", "BREAKPOINT")])).size).toBe(0)
        expect(runPositions(undefined).size).toBe(0)
    })
})
