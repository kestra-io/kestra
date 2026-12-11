import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {setActivePinia} from "pinia"
import {routedPinia} from "../../../tests/unit/memoryRouter"
import {ref} from "vue"
import type {FlowForExecution} from "@kestra-io/kestra-sdk"
import {i18nMount} from "../../../tests/unit/i18nMount"
import {useExecutionsStore} from "../../stores/executions"
import LoopIterationTree from "./LoopIterationTree.vue"
import type {ExecutionTaskRun} from "./executionTaskRun"
import {GANTT_TREE, LOOP_OUTPUTS_REFRESH_MS, LOOP_TYPE, createGanttTree, createTaskRunNode, type GanttTree} from "./gantt/ganttTree"

const mockExecution = vi.hoisted(() => vi.fn())
const loadTaskRunOutputs = vi.hoisted(() => vi.fn())
vi.mock("../../composables/useTaskRunOutputs", () => ({loadTaskRunOutputs}))
vi.mock("@kestra-io/kestra-sdk/executions", () => ({
    execution: (...args: unknown[]) => mockExecution(...args),
}))

const histories = [
    {state: "RUNNING", date: "2026-01-01T00:00:00Z"},
    {state: "SUCCESS", date: "2026-01-01T00:00:01Z"},
]

const iterationExecution = (id: string, value: string, index: number, state = "SUCCESS") => ({
    id,
    state: {current: state, histories},
    loopRun: {taskId: "per_region", taskRunId: "tr-region", index, value, parents: []},
})

const loopTaskRun = {id: "tr-region", taskId: "per_region", state: {current: "SUCCESS", histories}} as unknown as ExecutionTaskRun
const loopNode = createTaskRunNode({id: "root-execution", namespace: "company.team", flowId: "nested_loop_demo"}, loopTaskRun, LOOP_TYPE, [])

let tree: GanttTree
let findExecutions: ReturnType<typeof vi.spyOn>

function pageOf(total: number, size = 10) {
    return async (options: Record<string, unknown>) => {
        if (options.onlyTotal) return total
        const page = (options.page as number) ?? 1
        const start = (page - 1) * size
        const results = Array.from({length: Math.max(0, Math.min(size, total - start))}, (_, i) => iterationExecution(`it-${start + i}`, `REGION-${start + i}`, start + i))
        return {results, total}
    }
}

function mountTree(node = loopNode) {
    return i18nMount(LoopIterationTree, {
        props: {node},
        global: {
            provide: {[GANTT_TREE as symbol]: tree},
            stubs: {
                TaskRunActions: true,
                TaskIcon: true,
                Duration: true,
                RouterLink: {template: "<a><slot /></a>"},
            },
        },
    })
}

beforeEach(() => {
    setActivePinia(routedPinia())
    mockExecution.mockReset()
    loadTaskRunOutputs.mockReset()
    loadTaskRunOutputs.mockResolvedValue({})
    findExecutions = vi.spyOn(useExecutionsStore(), "findExecutions")
    tree = createGanttTree({compact: ref(false), levelFilter: ref(undefined)})
})

afterEach(() => {
    vi.useRealTimers()
})

describe("LoopIterationTree", () => {
    it("shouldFetchFirstPageScopedToLoopWhenMounted", async () => {
        findExecutions.mockImplementation(pageOf(3) as never)

        const wrapper = mountTree()
        await flushPromises()

        expect(findExecutions).toHaveBeenCalledWith(expect.objectContaining({
            "filters[parentId][EQUALS]": "root-execution",
            "filters[kind][EQUALS]": "LOOP",
            "filters[taskId][EQUALS]": "per_region",
            page: 1,
        }))
        expect(wrapper.findAll("[data-test='loop-iteration-row']")).toHaveLength(3)
        expect(wrapper.find("[data-test='loop-preview-footer']").exists()).toBe(false)
    })

    it("shouldListTheSubflowExecutionTaskRunsUnderTheSubflowTaskWhenItIsExpanded", async () => {
        useExecutionsStore().flow = {
            id: "nested_loop_demo",
            namespace: "company.team",
            tasks: [{id: "per_region", type: LOOP_TYPE, tasks: [{id: "call_subflow", type: "io.kestra.plugin.core.flow.Subflow"}]}],
        } as unknown as FlowForExecution
        const iterations = pageOf(1)
        findExecutions.mockImplementation((async (options: Record<string, unknown>) => {
            if (!options["filters[triggerExecutionId][IN]"]) return iterations(options)
            return {
                results: [
                    {id: "child-0", namespace: "demo.subflows", flowId: "subflow_add", state: {current: "SUCCESS", histories}, trigger: {variables: {executionId: "it-0", taskRunId: "tr-call"}}},
                    {id: "sibling", namespace: "demo.subflows", flowId: "other", state: {current: "SUCCESS", histories}, trigger: {variables: {executionId: "it-0", taskRunId: "tr-other"}}},
                ],
                total: 2,
            }
        }) as never)
        mockExecution.mockImplementation(async ({executionId}: {executionId: string}) => executionId === "child-0"
            ? {id: "child-0", taskRunList: [{id: "tr-compute", taskId: "compute", state: {current: "SUCCESS", histories}}]}
            : {id: "it-0", taskRunList: [{id: "tr-call", taskId: "call_subflow", state: {current: "SUCCESS", histories}}]})
        const wrapper = mountTree()
        await flushPromises()

        await wrapper.findAll("[data-test='gantt-row-chevron']")[0].trigger("click")
        await flushPromises()
        expect(findExecutions).not.toHaveBeenCalledWith(expect.objectContaining({"filters[triggerExecutionId][IN]": ["it-0"]}))
        await wrapper.get("[data-test='iteration-task-run'] [data-test='gantt-row-chevron']").trigger("click")
        await flushPromises()

        expect(findExecutions).toHaveBeenCalledWith(expect.objectContaining({"filters[triggerExecutionId][IN]": ["it-0"]}))
        expect(mockExecution).toHaveBeenCalledWith({executionId: "child-0"})
        expect(wrapper.findAll("[data-test='iteration-task-run']").map(row => row.text())).toEqual([
            expect.stringContaining("call_subflow"),
            expect.stringContaining("compute"),
        ])
    })

    it("shouldFetchIterationTaskRunsOnlyForTheRowWhoseChevronIsToggled", async () => {
        findExecutions.mockImplementation(pageOf(2) as never)
        mockExecution.mockResolvedValue({
            id: "it-0",
            taskRunList: [{id: "tr-extract", taskId: "extract", state: {current: "SUCCESS", histories}}],
        })
        const wrapper = mountTree()
        await flushPromises()
        expect(mockExecution).not.toHaveBeenCalled()

        await wrapper.findAll("[data-test='gantt-row-chevron']")[0].trigger("click")
        await flushPromises()

        expect(mockExecution).toHaveBeenCalledTimes(1)
        expect(mockExecution).toHaveBeenCalledWith({executionId: "it-0"})
        expect(wrapper.findAll("[data-test='iteration-task-run']")).toHaveLength(1)
    })

    it("shouldListTheInnerLoopIterationsWhenANestedLoopRowIsExpandedInsideAnIteration", async () => {
        useExecutionsStore().flow = {
            id: "nested_loop_demo",
            namespace: "company.team",
            tasks: [{id: "per_region", type: LOOP_TYPE, tasks: [{id: "per_quarter", type: LOOP_TYPE, tasks: []}]}],
        } as unknown as FlowForExecution
        findExecutions.mockImplementation((async (options: Record<string, unknown>) => {
            if (options.onlyTotal) return 1
            return options["filters[taskId][EQUALS]"] === "per_quarter"
                ? {results: [iterationExecution("inner-0", "Q1", 0)], total: 1}
                : {results: [iterationExecution("outer-0", "EMEA", 0)], total: 1}
        }) as never)
        mockExecution.mockResolvedValue({
            id: "outer-0",
            taskRunList: [{id: "tr-quarter", taskId: "per_quarter", state: {current: "SUCCESS", histories}}],
        })
        const wrapper = mountTree()
        await flushPromises()

        await wrapper.get("[data-test='gantt-row-chevron']").trigger("click")
        await flushPromises()
        await wrapper.get("[data-test='iteration-task-run'] [data-test='gantt-row-chevron']").trigger("click")
        await flushPromises()

        expect(findExecutions).toHaveBeenCalledWith(expect.objectContaining({
            "filters[parentId][EQUALS]": "outer-0",
            "filters[kind][EQUALS]": "LOOP",
            "filters[taskId][EQUALS]": "per_quarter",
        }))
        expect(wrapper.findAll("[data-test='loop-iteration-row']").map(row => row.text())).toEqual([
            expect.stringContaining("EMEA"),
            expect.stringContaining("Q1"),
        ])
    })

    it("shouldSelectIterationRowWithoutTogglingItWhenRowIsClicked", async () => {
        findExecutions.mockImplementation(pageOf(2) as never)
        const wrapper = mountTree()
        await flushPromises()

        await wrapper.findAll("[data-test='loop-iteration-row']")[1].trigger("click")

        expect(tree.selected.value?.key).toBe("it:it-1")
        expect(tree.isExpanded("it:it-1")).toBe(false)
        expect(mockExecution).not.toHaveBeenCalled()
    })

    it("shouldShowErrorWithRetryThatRefetchesWhenFirstPageFails", async () => {
        findExecutions
            .mockRejectedValueOnce(new Error("network error"))
            .mockImplementation(pageOf(1) as never)
        const wrapper = mountTree()
        await flushPromises()
        expect(wrapper.find("[data-test='loop-iteration-row']").exists()).toBe(false)

        await wrapper.findComponent({name: "KsAlert"}).findComponent({name: "KsButton"}).trigger("click")
        await flushPromises()

        expect(wrapper.find("[data-test='loop-iteration-row']").exists()).toBe(true)
    })

    it("shouldLoadNextPageWhenLoadMoreIsClicked", async () => {
        findExecutions.mockImplementation(pageOf(12) as never)
        const wrapper = mountTree()
        await flushPromises()
        expect(wrapper.findAll("[data-test='loop-iteration-row']")).toHaveLength(10)
        expect(wrapper.get("[data-test='loop-preview-footer']").text()).toContain("load_10_more")

        await wrapper.get("[data-test='loop-load-more']").trigger("click")
        await flushPromises()

        expect(wrapper.findAll("[data-test='loop-iteration-row']")).toHaveLength(12)
        expect(wrapper.find("[data-test='loop-load-more']").exists()).toBe(false)
    })

    it("shouldOnlyListFailedIterationsWhenGlobalFailedOnlyIsOn", async () => {
        findExecutions.mockImplementation((async (options: Record<string, unknown>) => {
            if (options.onlyTotal) return 2
            const failedOnly = options["filters[state][IN]"] !== undefined
            return {
                results: failedOnly
                    ? [iterationExecution("it-1", "AMER", 1, "FAILED")]
                    : [iterationExecution("it-0", "EMEA", 0), iterationExecution("it-1", "AMER", 1, "FAILED")],
                total: failedOnly ? 1 : 2,
            }
        }) as never)
        const wrapper = mountTree()
        await flushPromises()
        expect(wrapper.findAll("[data-test='loop-iteration-row']")).toHaveLength(2)

        tree.failedOnly.value = true
        await flushPromises()

        expect(wrapper.findAll("[data-test='loop-iteration-row']")).toHaveLength(1)
    })

    it("shouldRefreshTheRowsOfARunningLoopWithoutDroppingTheLoadedPages", async () => {
        vi.useFakeTimers()
        let state = "RUNNING"
        findExecutions.mockImplementation((async (options: Record<string, unknown>) => {
            if (options.onlyTotal) return 15
            const start = ((options.page as number) - 1) * (options.size as number)
            const results = Array.from({length: Math.max(0, Math.min(options.size as number, 15 - start))}, (_, i) => iterationExecution(`it-${start + i}`, `REGION-${start + i}`, start + i, state))
            return {results, total: 15}
        }) as never)
        loadTaskRunOutputs.mockImplementation(async () => ({iterationCount: 15, runningIterations: state === "RUNNING" ? 15 : 0, terminatedIterations: {}}))
        const runningLoop = createTaskRunNode({id: "root-execution", namespace: "company.team", flowId: "nested_loop_demo"}, {...loopTaskRun, state: {current: "RUNNING", histories}} as unknown as ExecutionTaskRun, LOOP_TYPE, [])

        const wrapper = mountTree(runningLoop)
        await vi.advanceTimersByTimeAsync(0)
        await wrapper.find("[data-test='loop-load-more']").trigger("click")
        await vi.advanceTimersByTimeAsync(0)
        expect(wrapper.findAll("[data-test='loop-iteration-row']")).toHaveLength(15)

        state = "SUCCESS"
        await vi.advanceTimersByTimeAsync(LOOP_OUTPUTS_REFRESH_MS)

        const rows = wrapper.findAll("[data-test='loop-iteration-row']")
        expect(rows).toHaveLength(15)
        expect(rows.every(row => row.text().includes("Success"))).toBe(true)
    })
})
